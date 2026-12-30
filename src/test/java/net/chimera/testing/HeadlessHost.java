// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.testing;

import net.vulkanmod.render.texture.SpriteUtil;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.Synchronization;
import net.vulkanmod.vulkan.Vulkan;
import net.vulkanmod.vulkan.device.DeviceManager;
import net.vulkanmod.vulkan.memory.MemoryManager;
import net.vulkanmod.vulkan.memory.MemoryTypes;
import net.vulkanmod.vulkan.queue.GraphicsQueue;
import net.vulkanmod.vulkan.texture.SamplerManager;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDebugUtilsMessengerCallbackDataEXT;
import org.lwjgl.vulkan.VkDebugUtilsMessengerCallbackEXT;
import org.lwjgl.vulkan.VkDebugUtilsMessengerCreateInfoEXT;
import org.lwjgl.vulkan.VkFenceCreateInfo;
import org.lwjgl.vulkan.VkLayerProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkSubmitInfo;
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;

import static net.chimera.testing.HeadlessVulkan.ok;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.EXTDebugUtils.*;
import static org.lwjgl.vulkan.VK10.*;

/**
 * VulkanMod's allocator, graphics queue, staging buffers and frames in flight on a headless device, as Vulkan and
 * Renderer set them up in game. One a JVM, as they are statics. With {@code -Pchimera.gpu.validation}, what the layer
 * reports fails {@link #assertValid}.
 */
public final class HeadlessHost implements AutoCloseable {
    public static final int FRAMES = 2;
    private static final String LAYER = "VK_LAYER_KHRONOS_validation";
    public final HeadlessVulkan.Device gpu;
    private final long[] fences = new long[FRAMES];
    private int frame;
    private final List<String> reported = new ArrayList<>();
    private VkDebugUtilsMessengerCallbackEXT callback;
    private long messenger;

    public HeadlessHost(String name) throws ReflectiveOperationException {
        boolean validated = System.getProperty("chimera.gpu.validation") != null;
        gpu = new HeadlessVulkan.Device(name, VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT,
                validated ? List.of(VK_EXT_DEBUG_UTILS_EXTENSION_NAME) : List.of(), physical -> List.of());
        if (validated) listen();
        DeviceManager.physicalDevice = gpu.physical();
        DeviceManager.vkDevice = gpu.device();
        DeviceManager.deviceProperties = VkPhysicalDeviceProperties.malloc();
        vkGetPhysicalDeviceProperties(gpu.physical(), DeviceManager.deviceProperties);
        DeviceManager.memoryProperties = VkPhysicalDeviceMemoryProperties.malloc();
        vkGetPhysicalDeviceMemoryProperties(gpu.physical(), DeviceManager.memoryProperties);
        set(Vulkan.class, null, "instance", gpu.instance());
        call(Vulkan.class, "createVma");
        try (MemoryStack stack = MemoryStack.stackPush()) {
            set(DeviceManager.class, null, "graphicsQueue", new GraphicsQueue(stack, gpu.family()));
            LongBuffer fence = stack.mallocLong(1);
            for (int i = 0; i < FRAMES; i++) {
                ok(vkCreateFence(gpu.device(), VkFenceCreateInfo.calloc(stack).sType$Default()
                        .flags(VK_FENCE_CREATE_SIGNALED_BIT), null, fence));
                fences[i] = fence.get(0);
            }
        }
        Field unsafe = Unsafe.class.getDeclaredField("theUnsafe");
        unsafe.setAccessible(true);
        Object renderer = ((Unsafe) unsafe.get(null)).allocateInstance(Renderer.class);
        set(Renderer.class, renderer, "framesNum", FRAMES);
        set(Renderer.class, null, "INSTANCE", renderer);
        MemoryTypes.createMemoryTypes();
        MemoryManager.createInstance(FRAMES);
        call(Vulkan.class, "createStagingBuffers");
    }

    private void listen() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer count = stack.mallocInt(1);
            ok(vkEnumerateInstanceLayerProperties(count, null));
            VkLayerProperties.Buffer layers = VkLayerProperties.malloc(count.get(0), stack);
            ok(vkEnumerateInstanceLayerProperties(count, layers));
            assertTrue(layers.stream().anyMatch(layer -> layer.layerNameString().equals(LAYER)), "no " + LAYER);
            callback = VkDebugUtilsMessengerCallbackEXT.create((severity, types, data, user) -> {
                reported.add(VkDebugUtilsMessengerCallbackDataEXT.create(data).pMessageString());
                return VK_FALSE;
            });
            LongBuffer handle = stack.mallocLong(1);
            ok(vkCreateDebugUtilsMessengerEXT(gpu.instance(), VkDebugUtilsMessengerCreateInfoEXT.calloc(stack)
                    .sType$Default().pfnUserCallback(callback)
                    .messageSeverity(VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT
                            | VK_DEBUG_UTILS_MESSAGE_SEVERITY_WARNING_BIT_EXT)
                    .messageType(VK_DEBUG_UTILS_MESSAGE_TYPE_VALIDATION_BIT_EXT), null, handle));
            messenger = handle.get(0);
        }
        System.out.println("[gpu] with " + LAYER);
    }

    /** Fails on what the validation layer has reported since the last call. */
    public void assertValid() {
        vkDeviceWaitIdle(gpu.device());
        List<String> found = List.copyOf(reported);
        reported.clear();
        assertEquals(List.of(), found, "validation messages");
    }

    private static void set(Class<?> owner, Object instance, String name, Object value)
            throws ReflectiveOperationException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(instance, value);
    }

    private static void call(Class<?> owner, String name) throws ReflectiveOperationException {
        Method method = owner.getDeclaredMethod(name);
        method.setAccessible(true);
        method.invoke(null);
    }

    /** Renderer.preInitFrame: waits for the slot's last frame, then frees what was let go of during it. */
    public void beginFrame() {
        ok(vkWaitForFences(gpu.device(), fences[frame], true, 10_000_000_000L));
        // uploads outside a recording still read the staging memory; Renderer waits for them before it submits
        Synchronization.INSTANCE.waitFences();
        MemoryManager.getInstance().initFrame(frame);
        Vulkan.getStagingBuffer().reset();
    }

    /** TextureManager.tick with VulkanMod's mixin, on the last tick before a frame. */
    public void uploadTick(Runnable tick) {
        GraphicsQueue queue = DeviceManager.getGraphicsQueue();
        SpriteUtil.setDoUpload(true);
        queue.startRecording();
        tick.run();
        SpriteUtil.transitionLayouts(queue.getCommandBuffer().getHandle());
        queue.endRecordingAndSubmit();
    }

    /** The same on a tick that another follows before the frame. */
    public void earlierTick(Runnable tick) {
        SpriteUtil.setDoUpload(false);
        tick.run();
    }

    /** Submits the frame, whose fence covers all that was submitted before, and moves to the next slot. */
    public void endFrame() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ok(vkResetFences(gpu.device(), fences[frame]));
            ok(vkQueueSubmit(gpu.queue(), VkSubmitInfo.calloc(stack).sType$Default(), fences[frame]));
        }
        frame = (frame + 1) % FRAMES;
        try {
            set(Renderer.class, null, "currentFrame", frame);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    /** Every level's texels, leaving the image shader-readable. */
    public int[][] read(VulkanImage image) {
        int[][] read = new int[image.mipLevels][];
        for (int level = 0; level < image.mipLevels; level++) {
            int height = image.height >> level;
            read[level] = new int[(image.width >> level) * height];
            try (HostBuffer target = new HostBuffer(gpu, (long) read[level].length * Integer.BYTES,
                    VK_BUFFER_USAGE_TRANSFER_DST_BIT)) {
                read(image, level, 0, height, target);
                target.mapped.asIntBuffer().get(read[level]);
            }
        }
        return read;
    }

    /** Some rows of a level into {@code target}, leaving the image shader-readable. */
    public void read(VulkanImage image, int level, int y, int rows, HostBuffer target) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandBuffer command = gpu.begin();
            image.transitionImageLayout(stack, command, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            vkCmdCopyImageToBuffer(command, image.getId(), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, target.buffer,
                    VkBufferImageCopy.calloc(1, stack)
                            .imageSubresource(layers -> layers.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(level)
                                    .layerCount(1))
                            .imageOffset(corner -> corner.y(y))
                            .imageExtent(extent -> extent.set(image.width >> level, rows, 1)));
            HostBuffer.hostReads(stack, command);
            image.transitionImageLayout(stack, command, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            gpu.submitAndWait(stack);
        }
    }

    /** As Vulkan.cleanUp ends a game: what is still held goes now. */
    @Override
    public void close() {
        vkDeviceWaitIdle(gpu.device());
        SamplerManager.cleanUp();
        MemoryManager.cleanUp();
        Vma.vmaDestroyAllocator(Vulkan.getAllocator());
        DeviceManager.getGraphicsQueue().cleanUp();
        for (long fence : fences) vkDestroyFence(gpu.device(), fence, null);
        if (messenger != 0) {
            vkDestroyDebugUtilsMessengerEXT(gpu.instance(), messenger, null);
            callback.free();
        }
        gpu.close();
    }
}
