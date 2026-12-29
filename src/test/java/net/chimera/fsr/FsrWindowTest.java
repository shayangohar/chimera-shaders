// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import net.chimera.framegen.FrameInputs;
import net.chimera.testing.GpuImage;
import net.chimera.testing.HeadlessVulkan;
import org.junit.jupiter.api.Test;
import org.lwjgl.PointerBuffer;
import org.lwjgl.glfw.GLFWVulkan;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkImageCopy;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPresentInfoKHR;
import org.lwjgl.vulkan.VkSemaphoreCreateInfo;
import org.lwjgl.vulkan.VkSurfaceCapabilitiesKHR;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;

import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

import static net.chimera.testing.HeadlessVulkan.ok;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.system.MemoryUtil.memAddress;
import static org.lwjgl.system.MemoryUtil.memGetLong;
import static org.lwjgl.vulkan.EXTDebugUtils.VK_EXT_DEBUG_UTILS_EXTENSION_NAME;
import static org.lwjgl.vulkan.KHRSurface.*;
import static org.lwjgl.vulkan.KHRSwapchain.VK_KHR_SWAPCHAIN_EXTENSION_NAME;
import static org.lwjgl.vulkan.VK10.*;

/**
 * AMD's frame generation on a real swapchain, apart from Minecraft, through the class that runs it in the game. Opens
 * a window, so it asks for {@code -Pchimera.fsr.window=true} beside {@code -Pchimera.gpu=true} and
 * {@code -Pchimera.fsr.dir}.
 */
final class FsrWindowTest {
    private static final int FRAME_MILLIS = 10;
    /** The struct type of ffxDispatchDescFrameGeneration. */
    private static final long GENERATE = 0x00020003;
    private static final int TRANSFER = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT
            | VK_IMAGE_USAGE_SAMPLED_BIT;

    /** What a player does to the window and the settings, with frames between, then Vulkan's own swapchain again. */
    @Test
    void framesGenerateThroughWhatAPlayerDoes() throws InterruptedException {
        try (Window window = new Window()) {
            window.createSwapchain(true);
            window.generates(240);
            window.vsync = true;
            window.createSwapchain(false);
            window.presentsPlainly(60);
            window.createSwapchain(true);
            window.generates(60);
            // a menu hands over no inputs
            window.presentsPlainly(60);
            window.vsync = false;
            for (int[] size : new int[][] {{960, 540}, {1300, 731}, {800, 600}, {1024, 576}, {1280, 720}}) {
                window.resize(size[0], size[1]);
                window.createSwapchain(true);
                window.generates(20);
            }
            window.minimise();
            window.createSwapchain(true);
            window.generates(60);
            window.presentsPlainly(30);
            window.generates(60);
            for (int turn = 0; turn < 3; turn++) {
                window.createSwapchain(false);
                assertFalse(window.generator.ready(), "Vulkan's own swapchain while the setting is off");
                window.presentsPlainly(30);
                window.createSwapchain(true);
                window.generates(30);
            }
            window.createSwapchain(false);
            window.presentsPlainly(60);
        }
    }

    /** A game that only kept AMD's ready: Vulkan's own swapchain through a resize, then AMD's for the first time. */
    @Test
    void whatIsKeptReadyTurnsOnLater() throws InterruptedException {
        try (Window window = new Window()) {
            window.createSwapchain(false);
            window.presentsPlainly(60);
            window.resize(960, 540);
            window.createSwapchain(false);
            window.presentsPlainly(30);
            for (int turn = 0; turn < 2; turn++) {
                window.createSwapchain(true);
                window.generates(60);
                window.createSwapchain(false);
                window.presentsPlainly(30);
            }
        }
    }

    /** A window with a device made as the game makes it with AMD's method saved. */
    private static final class Window implements AutoCloseable {
        private final long window;
        private final HeadlessVulkan.Device gpu;
        private long surface;
        private FsrGenerator generator;
        /** The generated frames AMD's library had recorded, and the calls it refused. */
        private final AtomicInteger generated = new AtomicInteger();
        private final Queue<String> refused = new ConcurrentLinkedQueue<>();
        private boolean vsync;
        private final long acquired;
        private final long rendered;
        private long swapchain;
        private int width;
        private int height;
        private int format;
        private final List<Long> images = new ArrayList<>();
        /** The frame before any interface, and the world's depth and motion. */
        private GpuImage colour;
        private GpuImage depth;
        private GpuImage motion;
        private int drawn;

        Window() {
            assumeTrue(Boolean.getBoolean("chimera.fsr.window"), "opens a window with -Pchimera.fsr.window=true");
            HeadlessVulkan.assumeEnabled();
            FsrTestDevice.loadFrames();
            assertTrue(glfwInit(), "GLFW won't start");
            glfwWindowHint(GLFW_CLIENT_API, GLFW_NO_API);
            // the keyboard stays where it was
            glfwWindowHint(GLFW_FOCUSED, GLFW_FALSE);
            glfwWindowHint(GLFW_FOCUS_ON_SHOW, GLFW_FALSE);
            window = glfwCreateWindow(1280, 720, "Chimera FSR Frame Generation test", NULL, NULL);
            assertTrue(window != NULL, "no window");
            PointerBuffer required = GLFWVulkan.glfwGetRequiredInstanceExtensions();
            assertTrue(required != null, "GLFW finds no Vulkan surface extensions");
            List<String> instance = new ArrayList<>();
            for (int index = 0; index < required.remaining(); index++) instance.add(required.getStringUTF8(index));
            // the validation layer then names what AMD leaves behind
            if (System.getenv("VK_INSTANCE_LAYERS") != null) instance.add(VK_EXT_DEBUG_UTILS_EXTENSION_NAME);
            gpu = new HeadlessVulkan.Device("fsr-window", VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT, instance,
                    physical -> {
                        List<String> extensions = new ArrayList<>(FsrTestDevice.extensions(physical));
                        extensions.add(VK_KHR_SWAPCHAIN_EXTENSION_NAME);
                        return extensions;
                    }, new HeadlessVulkan.Creation() {
                        @Override
                        public int createDevice(VkPhysicalDevice physical, VkDeviceCreateInfo create,
                                PointerBuffer out) {
                            return Window.this.createDevice(physical, create, out);
                        }
                    });
            try (MemoryStack stack = MemoryStack.stackPush()) {
                LongBuffer handle = stack.mallocLong(1);
                VkSemaphoreCreateInfo semaphore = VkSemaphoreCreateInfo.calloc(stack).sType$Default();
                ok(vkCreateSemaphore(gpu.device(), semaphore, null, handle));
                acquired = handle.get(0);
                ok(vkCreateSemaphore(gpu.device(), semaphore, null, handle));
                rendered = handle.get(0);
            }
        }

        private int createDevice(VkPhysicalDevice physical, VkDeviceCreateInfo create, PointerBuffer out) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                LongBuffer handle = stack.mallocLong(1);
                ok(GLFWVulkan.glfwCreateWindowSurface(physical.getInstance(), window, null, handle));
                surface = handle.get(0);
                FsrTestDevice.enableAsTheGameDoes(physical, create, stack);
                generator = FsrGenerator.prepare(new FsrGenerator.Host(
                        () -> FsrGame.of(gpu.device(), gpu.queue().address(), gpu.family()), () -> FsrVersion.AUTO,
                        (part, version) -> System.out.println("[chimera] AMD starts " + part + " " + version)),
                        game -> new FsrApi(heard(FsrApi.library(FsrTestDevice.sdk().resolve("signedbin"),
                                List.of(FsrLibraries.FRAMES.getFirst()))), game.library()),
                        physical, create, surface, stack);
                assertTrue(generator != null, "the device has the queues AMD's swapchain needs");
                int result = vkCreateDevice(physical, create, null, out);
                create.pNext(NULL);
                return result;
            }
        }

        private FsrApi.Library heard(FsrApi.Library amd) {
            return (function, context, desc) -> {
                int result = amd.call(function, context, desc);
                long type = desc == NULL ? 0 : memGetLong(desc);
                if (type == GENERATE && result == 0) generated.incrementAndGet();
                if (result != 0) refused.add(function + " 0x" + Long.toHexString(type) + ": " + FsrApi.result(result));
                return result;
            };
        }

        /** As VulkanMod does: the device idles, the new swapchain is made from the old, and the old one goes. */
        void createSwapchain(boolean generating) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                if (swapchain != NULL) ok(generator.waitIdle());
                VkSurfaceCapabilitiesKHR capabilities = VkSurfaceCapabilitiesKHR.calloc(stack);
                ok(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(gpu.physical(), surface, capabilities));
                width = capabilities.currentExtent().width();
                height = capabilities.currentExtent().height();
                format = VK_FORMAT_B8G8R8A8_UNORM;
                LongBuffer handle = stack.mallocLong(1);
                long old = swapchain;
                ok(generator.createSwapchain(VkSwapchainCreateInfoKHR.calloc(stack).sType$Default().surface(surface)
                        .minImageCount(Math.max(3, capabilities.minImageCount())).imageFormat(format)
                        .imageColorSpace(VK_COLOR_SPACE_SRGB_NONLINEAR_KHR)
                        .imageExtent(extent -> extent.set(width, height)).imageArrayLayers(1)
                        .imageUsage(VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT
                                | VK_IMAGE_USAGE_TRANSFER_DST_BIT)
                        .imageSharingMode(VK_SHARING_MODE_EXCLUSIVE).preTransform(capabilities.currentTransform())
                        .compositeAlpha(VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR)
                        .presentMode(vsync ? VK_PRESENT_MODE_FIFO_KHR : VK_PRESENT_MODE_IMMEDIATE_KHR)
                        .clipped(true).oldSwapchain(old), memAddress(handle), generating));
                if (old != NULL) generator.destroySwapchain(old);
                swapchain = handle.get(0);
                assertEquals(generating, generator.ready(), "AMD's swapchain: " + generator.refusal());
                IntBuffer count = stack.mallocInt(1);
                ok(generator.swapchainImages(swapchain, memAddress(count), NULL));
                LongBuffer handles = stack.mallocLong(count.get(0));
                ok(generator.swapchainImages(swapchain, memAddress(count), memAddress(handles)));
                images.clear();
                for (int index = 0; index < count.get(0); index++) images.add(handles.get(index));
            }
            freeImages();
            colour = image(format, TRANSFER | VK_IMAGE_USAGE_STORAGE_BIT);
            depth = image(VK_FORMAT_R32_SFLOAT, TRANSFER | VK_IMAGE_USAGE_STORAGE_BIT);
            motion = image(VK_FORMAT_R16G16_SFLOAT, TRANSFER | VK_IMAGE_USAGE_STORAGE_BIT);
        }

        private GpuImage image(int imageFormat, int usage) {
            return new GpuImage(gpu, imageFormat, width, height, usage, VK_IMAGE_ASPECT_COLOR_BIT,
                    VK_IMAGE_ASPECT_COLOR_BIT);
        }

        private void freeImages() {
            for (GpuImage image : new GpuImage[] {colour, depth, motion}) if (image != null) image.close();
        }

        void resize(int toWidth, int toHeight) throws InterruptedException {
            glfwSetWindowSize(window, toWidth, toHeight);
            for (int poll = 0; poll < 10; poll++) {
                glfwPollEvents();
                Thread.sleep(30);
            }
        }

        /** Frames go on until Vulkan says the window has no size, as VulkanMod's do, then wait for its return. */
        void minimise() throws InterruptedException {
            glfwIconifyWindow(window);
            for (int frame = 0; frame < 30 && glfwGetWindowAttrib(window, GLFW_ICONIFIED) == GLFW_FALSE; frame++) {
                glfwPollEvents();
                Thread.sleep(30);
            }
            ok(generator.waitIdle());
            Thread.sleep(300);
            glfwRestoreWindow(window);
            for (int poll = 0; poll < 10; poll++) {
                glfwPollEvents();
                Thread.sleep(30);
            }
        }

        void generates(int count) throws InterruptedException {
            int before = generated.get();
            time(count, true);
            // AMD holds the newest frame back, and starts a new swapchain without one
            assertTrue(generated.get() - before >= count - 3, "AMD generated " + (generated.get() - before) + " of "
                    + count);
            assertTrue(generator.showsGenerated());
            assertTrue(refused.isEmpty(), () -> "AMD refused " + refused);
        }

        void presentsPlainly(int count) throws InterruptedException {
            time(count, false);
        }

        private void time(int count, boolean inputs) throws InterruptedException {
            long first = 0;
            long slowest = 0;
            long start = System.nanoTime();
            for (int frame = 0; frame < count; frame++) {
                long before = System.nanoTime();
                frame(frame == 0 || !inputs, inputs);
                assertEquals(inputs ? 2 : 1, generator.shown(), "a generated frame only beside a frame with inputs");
                long took = System.nanoTime() - before;
                if (frame == 0) first = took;
                else slowest = Math.max(slowest, took);
            }
            System.out.printf(Locale.ROOT, "[chimera] %dx%d%s, %s: the first of %d frames in %.1f ms, the others in"
                    + " %.1f, at most %.1f%n", width, height, vsync ? " with VSync" : "", inputs ? "AMD generates"
                    : generator.ready() ? "AMD shows plain frames" : "Vulkan's own", count, first / 1e6,
                    (System.nanoTime() - start - first) / 1e6 / (count - 1), slowest / 1e6);
        }

        /** One frame as the game runs it, which under a menu or with the setting off hands over no inputs. */
        private void frame(boolean reset, boolean inputs) throws InterruptedException {
            generator.frameStart();
            Thread.sleep(FRAME_MILLIS);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                IntBuffer index = stack.mallocInt(1);
                ok(generator.acquire(swapchain, -1L, acquired, NULL, memAddress(index)));
                VkCommandBuffer command = gpu.begin();
                draw(stack, command, images.get(index.get(0)));
                if (inputs) {
                    assertNull(generator.inputs(command, new FrameInputs(
                            FsrFrameConventionTest.camera(width, height, reset),
                            FsrFrameConventionTest.view(depth, depth.image),
                            FsrFrameConventionTest.view(motion, motion.image),
                            FsrFrameConventionTest.view(colour, colour.image), FRAME_MILLIS)));
                }
                gpu.submitAndWait(stack, acquired, rendered);
                assertNull(generator.beforePresent(inputs ? 1 : 0));
                ok(generator.present(gpu.queue().address(), VkPresentInfoKHR.calloc(stack).sType$Default()
                        .pWaitSemaphores(stack.longs(rendered)).swapchainCount(1).pSwapchains(stack.longs(swapchain))
                        .pImageIndices(index).address()));
                assertNull(generator.afterPresent());
            }
            glfwPollEvents();
        }

        /** The world, a colour that drifts, copied to the acquired image, which ends in the layout that presents. */
        private void draw(MemoryStack stack, VkCommandBuffer command, long target) {
            float drift = (drawn++ % 200) / 200F;
            clear(stack, command, colour, drift, 0.3F, 0.5F);
            clear(stack, command, depth, 0.99F, 0, 0);
            clear(stack, command, motion, 0, 0, 0);
            GpuImage.transition(stack, command, target, colour.range(stack), VK_IMAGE_LAYOUT_UNDEFINED,
                    VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            colour.transition(stack, command, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            vkCmdCopyImage(command, colour.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, target,
                    VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VkImageCopy.calloc(1, stack)
                            .srcSubresource(layers -> layers.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1))
                            .dstSubresource(layers -> layers.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1))
                            .extent(extent -> extent.set(width, height, 1)));
            colour.transition(stack, command, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            GpuImage.transition(stack, command, target, colour.range(stack), VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    generator.presentLayout());
        }

        private static void clear(MemoryStack stack, VkCommandBuffer command, GpuImage image, float red, float green,
                float blue) {
            image.transition(stack, command, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            vkCmdClearColorImage(command, image.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VkClearColorValue.calloc(stack).float32(0, red).float32(1, green).float32(2, blue).float32(3, 1),
                    image.range(stack));
            image.transition(stack, command, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        }

        @Override
        public void close() {
            System.out.println("[chimera] AMD generated " + generated + " frames beside " + drawn + " drawn; refused "
                    + refused);
            if (swapchain != NULL) {
                generator.waitIdle();
                generator.destroySwapchain(swapchain);
            }
            freeImages();
            vkDestroySemaphore(gpu.device(), acquired, null);
            vkDestroySemaphore(gpu.device(), rendered, null);
            vkDestroySurfaceKHR(gpu.instance(), surface, null);
            gpu.close();
            glfwDestroyWindow(window);
            glfwTerminate();
        }
    }
}
