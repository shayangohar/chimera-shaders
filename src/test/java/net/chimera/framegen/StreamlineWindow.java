// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import net.chimera.dlss.NativeCall;
import net.chimera.testing.GpuImage;
import net.chimera.testing.HeadlessVulkan;
import org.lwjgl.PointerBuffer;
import org.lwjgl.glfw.GLFWNativeWin32;
import org.lwjgl.glfw.GLFWVidMode;
import org.lwjgl.glfw.GLFWVulkan;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.SharedLibrary;
import org.lwjgl.system.windows.WindowsLibrary;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkInstanceCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceDynamicRenderingFeaturesKHR;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan11Features;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan12Features;
import org.lwjgl.vulkan.VkPresentInfoKHR;
import org.lwjgl.vulkan.VkSemaphoreCreateInfo;
import org.lwjgl.vulkan.VkSubmitInfo;
import org.lwjgl.vulkan.VkSurfaceCapabilitiesKHR;
import org.lwjgl.vulkan.VkSurfaceFormatKHR;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;
import org.lwjgl.vulkan.VkWin32SurfaceCreateInfoKHR;

import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

import static net.chimera.testing.HeadlessVulkan.ok;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.lwjgl.glfw.GLFW.GLFW_CLIENT_API;
import static org.lwjgl.glfw.GLFW.GLFW_DONT_CARE;
import static org.lwjgl.glfw.GLFW.GLFW_FALSE;
import static org.lwjgl.glfw.GLFW.GLFW_NO_API;
import static org.lwjgl.glfw.GLFW.GLFW_RESIZABLE;
import static org.lwjgl.glfw.GLFW.glfwCreateWindow;
import static org.lwjgl.glfw.GLFW.glfwDestroyWindow;
import static org.lwjgl.glfw.GLFW.glfwGetPrimaryMonitor;
import static org.lwjgl.glfw.GLFW.glfwGetVideoMode;
import static org.lwjgl.glfw.GLFW.glfwIconifyWindow;
import static org.lwjgl.glfw.GLFW.glfwInit;
import static org.lwjgl.glfw.GLFW.glfwPollEvents;
import static org.lwjgl.glfw.GLFW.glfwRestoreWindow;
import static org.lwjgl.glfw.GLFW.glfwSetWindowMonitor;
import static org.lwjgl.glfw.GLFW.glfwSetWindowSize;
import static org.lwjgl.glfw.GLFW.glfwTerminate;
import static org.lwjgl.glfw.GLFW.glfwWindowHint;
import static org.lwjgl.system.APIUtil.apiCreateLibrary;
import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.system.MemoryUtil.memAddress;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_pointer;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_uint32;
import static org.lwjgl.vulkan.KHRDynamicRendering.VK_KHR_DYNAMIC_RENDERING_EXTENSION_NAME;
import static org.lwjgl.vulkan.KHRSurface.VK_COLOR_SPACE_SRGB_NONLINEAR_KHR;
import static org.lwjgl.vulkan.KHRSurface.VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR;
import static org.lwjgl.vulkan.KHRSurface.VK_PRESENT_MODE_IMMEDIATE_KHR;
import static org.lwjgl.vulkan.KHRSurface.vkGetPhysicalDeviceSurfaceCapabilitiesKHR;
import static org.lwjgl.vulkan.KHRSurface.vkGetPhysicalDeviceSurfaceFormatsKHR;
import static org.lwjgl.vulkan.KHRSwapchain.VK_KHR_SWAPCHAIN_EXTENSION_NAME;
import static org.lwjgl.vulkan.VK10.*;

/**
 * A window with a device and swapchain made through Streamline, apart from Minecraft, for a test that runs with
 * {@code -Pchimera.gpu=true} and {@code -Pchimera.streamline.dir=<folder of Streamline's libraries>}; skips the
 * test otherwise. It shows on the desktop while the test runs.
 */
final class StreamlineWindow implements AutoCloseable {
    /** Chimera's NGX project, as the game gives it. */
    static final String PROJECT_ID = "6d1d8a3e-5b0c-4f7e-9a42-c4e1d7b0f35a";
    private static final int WIDTH = 1280;
    private static final int HEIGHT = 720;
    private static final SharedLibrary USER = apiCreateLibrary("user32");
    private static final SharedLibrary KERNEL = apiCreateLibrary("kernel32");
    private static final NativeCall POINTER = NativeCall.returningPointer();
    private static final NativeCall NUMBER = NativeCall.returningInt();
    private static final NativeCall BOOLEAN_OF_POINTER = NativeCall.returningInt(ffi_type_pointer);
    private static final NativeCall WINDOW_THREAD = NativeCall.returningInt(ffi_type_pointer, ffi_type_pointer);
    private static final NativeCall ATTACH = NativeCall.returningInt(ffi_type_uint32, ffi_type_uint32,
            ffi_type_uint32);

    final Streamline streamline;
    final HeadlessVulkan.Device gpu;
    private final long window;
    private final long hwnd;
    /** The window that had the focus before this one took it. */
    private final long before;
    private final long surface;
    private final long acquired;
    private final long rendered;
    private long swapchain;
    private final GenerationSwapchain plugin = new GenerationSwapchain();
    /** The swapchain calls as the game makes them. */
    private final GenerationSwapchain.Calls calls = new GenerationSwapchain.Calls() {
        @Override
        public int create(long createInfo, long swapchainOut) {
            return streamline.createSwapchain(gpu.device().address(), createInfo, swapchainOut);
        }

        @Override
        public void destroy(long old) {
            streamline.destroySwapchain(gpu.device().address(), old);
        }

        @Override
        public void stop() {
            if (frames.generating() == 0) return;
            frames.stop();
            ok(streamline.deviceWaitIdle(gpu.device().address()));
        }

        @Override
        public int setLoaded(boolean loaded) {
            if (!loaded) streamline.freeResources();
            return streamline.setLoaded(Streamline.FRAME_GENERATION, loaded);
        }
    };
    /** The game's frames through this window, by the class that runs them in the game. */
    final GenerationFrames frames;
    final List<Long> images = new ArrayList<>();
    int format;
    int width;
    int height;
    /** The acquired swapchain image. */
    int image;
    /** The sl::Result of asking, before the device existed, whether Frame Generation runs on its GPU. */
    int supported;

    StreamlineWindow(String name, Path logs) {
        this(name, logs, List::of, physical -> List.of());
    }

    /** With the first swapchain made as the game makes it with Frame Generation off, or on. */
    StreamlineWindow(String name, Path logs, boolean generation) {
        this(name, logs, List::of, physical -> List.of(), generation);
    }

    StreamlineWindow(String name, Path logs, Supplier<List<String>> ngxInstanceExtensions,
            Function<VkPhysicalDevice, List<String>> ngxDeviceExtensions) {
        this(name, logs, ngxInstanceExtensions, ngxDeviceExtensions, true);
    }

    /** With the extensions NGX asks for, asked once Streamline is up, as the game asks. */
    StreamlineWindow(String name, Path logs, Supplier<List<String>> ngxInstanceExtensions,
            Function<VkPhysicalDevice, List<String>> ngxDeviceExtensions, boolean generation) {
        HeadlessVulkan.assumeEnabled();
        String folder = System.getProperty("chimera.streamline.dir", "");
        assumeTrue(!folder.isEmpty(), "runs with -Pchimera.streamline.dir=<folder of Streamline's libraries>");
        assumeTrue(!"1".equals(System.getenv("ENABLE_VULKAN_RENDERDOC_CAPTURE")), "RenderDoc's layer is on");
        streamline = Streamline.load(Path.of(folder));
        frames = new GenerationFrames(streamline);
        streamline.init("test", PROJECT_ID, true, logs);
        assertTrue(glfwInit(), "GLFW won't start");
        glfwWindowHint(GLFW_CLIENT_API, GLFW_NO_API);
        glfwWindowHint(GLFW_RESIZABLE, GLFW_FALSE);
        window = glfwCreateWindow(WIDTH, HEIGHT, name, NULL, NULL);
        assertTrue(window != NULL, "no window");
        hwnd = GLFWNativeWin32.glfwGetWin32Window(window);
        before = takeFocus(hwnd);
        List<String> instanceExtensions = new ArrayList<>();
        PointerBuffer required = GLFWVulkan.glfwGetRequiredInstanceExtensions();
        assertTrue(required != null, "GLFW finds no Vulkan surface extensions");
        for (int index = 0; index < required.remaining(); index++) {
            instanceExtensions.add(required.getStringUTF8(index));
        }
        instanceExtensions.addAll(ngxInstanceExtensions.get());
        gpu = new HeadlessVulkan.Device(name, VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT, instanceExtensions,
                physical -> {
                    List<String> extensions = new ArrayList<>(List.of(VK_KHR_SWAPCHAIN_EXTENSION_NAME,
                            VK_KHR_DYNAMIC_RENDERING_EXTENSION_NAME));
                    extensions.addAll(ngxDeviceExtensions.apply(physical));
                    return extensions;
                }, new HeadlessVulkan.Creation() {
                    @Override
                    public int createInstance(VkInstanceCreateInfo create, PointerBuffer out) {
                        return streamline.createInstance(create.address(), memAddress(out));
                    }

                    @Override
                    public int enumeratePhysicalDevices(VkInstance instance, IntBuffer count, PointerBuffer devices) {
                        return streamline.enumeratePhysicalDevices(instance.address(), memAddress(count),
                                devices == null ? NULL : memAddress(devices));
                    }

                    @Override
                    public int createDevice(VkPhysicalDevice physical, VkDeviceCreateInfo create, PointerBuffer out) {
                        // the game asks before it lets Streamline make the device
                        supported = streamline.supported(Streamline.FRAME_GENERATION, physical);
                        // the feature chain Chimera puts on VulkanMod's device, which Streamline adds its own to
                        try (MemoryStack stack = MemoryStack.stackPush()) {
                            VkPhysicalDeviceDynamicRenderingFeaturesKHR dynamic =
                                    VkPhysicalDeviceDynamicRenderingFeaturesKHR.calloc(stack).sType$Default()
                                            .dynamicRendering(true);
                            VkPhysicalDeviceVulkan12Features vulkan12 = VkPhysicalDeviceVulkan12Features
                                    .calloc(stack).sType$Default().bufferDeviceAddress(true)
                                    .pNext(dynamic.address());
                            create.pEnabledFeatures(VkPhysicalDeviceFeatures.calloc(stack).samplerAnisotropy(true))
                                    .pNext(VkPhysicalDeviceVulkan11Features.calloc(stack).sType$Default()
                                            .shaderDrawParameters(true).pNext(vulkan12.address()).address());
                            return streamline.createDevice(physical.address(), create.address(), memAddress(out));
                        } finally {
                            create.pNext(NULL);
                        }
                    }
                });
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer handle = stack.mallocLong(1);
            ok(streamline.createWin32Surface(gpu.instance().address(), VkWin32SurfaceCreateInfoKHR.calloc(stack)
                    .sType$Default().hinstance(WindowsLibrary.HINSTANCE)
                    .hwnd(hwnd).address(), memAddress(handle)));
            surface = handle.get(0);
            VkSemaphoreCreateInfo semaphore = VkSemaphoreCreateInfo.calloc(stack).sType$Default();
            ok(vkCreateSemaphore(gpu.device(), semaphore, null, handle));
            acquired = handle.get(0);
            ok(vkCreateSemaphore(gpu.device(), semaphore, null, handle));
            rendered = handle.get(0);
        }
        // as the game asks once its device is up
        frames.learnMax();
        createSwapchain(generation);
    }

    /**
     * Makes the swapchain as VulkanMod does once the device idles: the new one from the old, then the old one
     * destroyed, all through the class that loads and unloads the Frame Generation plugin in the game.
     */
    void createSwapchain(boolean generation) {
        long device = gpu.device().address();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ok(streamline.deviceWaitIdle(device));
            long old = swapchain;
            VkSurfaceCapabilitiesKHR capabilities = VkSurfaceCapabilitiesKHR.calloc(stack);
            ok(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(gpu.physical(), surface, capabilities));
            IntBuffer count = stack.mallocInt(1);
            ok(vkGetPhysicalDeviceSurfaceFormatsKHR(gpu.physical(), surface, count, null));
            VkSurfaceFormatKHR.Buffer formats = VkSurfaceFormatKHR.calloc(count.get(0), stack);
            ok(vkGetPhysicalDeviceSurfaceFormatsKHR(gpu.physical(), surface, count, formats));
            format = formats.get(0).format();
            for (VkSurfaceFormatKHR offered : formats) {
                if (offered.format() == VK_FORMAT_R8G8B8A8_UNORM
                        && offered.colorSpace() == VK_COLOR_SPACE_SRGB_NONLINEAR_KHR) {
                    format = VK_FORMAT_R8G8B8A8_UNORM;
                }
            }
            width = capabilities.currentExtent().width();
            height = capabilities.currentExtent().height();
            LongBuffer handle = stack.mallocLong(1);
            ok(plugin.create(calls, VkSwapchainCreateInfoKHR.calloc(stack)
                    .sType$Default().surface(surface).minImageCount(Math.max(3, capabilities.minImageCount()))
                    .imageFormat(format).imageColorSpace(VK_COLOR_SPACE_SRGB_NONLINEAR_KHR)
                    .imageExtent(extent -> extent.set(width, height)).imageArrayLayers(1)
                    .imageUsage(VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT
                            | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_SAMPLED_BIT)
                    .imageSharingMode(VK_SHARING_MODE_EXCLUSIVE).preTransform(capabilities.currentTransform())
                    .compositeAlpha(VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR).presentMode(VK_PRESENT_MODE_IMMEDIATE_KHR)
                    .clipped(true).oldSwapchain(old), memAddress(handle), generation));
            if (old != NULL) plugin.destroy(calls, old);
            swapchain = handle.get(0);
            ok(streamline.swapchainImages(gpu.device().address(), swapchain, memAddress(count), NULL));
            LongBuffer handles = stack.mallocLong(count.get(0));
            ok(streamline.swapchainImages(gpu.device().address(), swapchain, memAddress(count),
                    memAddress(handles)));
            images.clear();
            for (int index = 0; index < count.get(0); index++) images.add(handles.get(index));
        }
    }

    /** Stops generation and lets its frames go out, as the game does ahead of a fullscreen change. */
    void stopGeneration() {
        calls.stop();
    }

    /** Resizes the window itself, as a player's drag does: the swapchain is out of date from here. */
    void resize(int toWidth, int toHeight) throws InterruptedException {
        glfwSetWindowSize(window, toWidth, toHeight);
        settle();
    }

    /** Takes the whole primary monitor at its own video mode, or returns to the window. */
    void fullscreen(boolean on) throws InterruptedException {
        if (on) {
            long monitor = glfwGetPrimaryMonitor();
            GLFWVidMode mode = glfwGetVideoMode(monitor);
            assertTrue(mode != null, "no video mode");
            glfwSetWindowMonitor(window, monitor, 0, 0, mode.width(), mode.height(), mode.refreshRate());
        } else {
            glfwSetWindowMonitor(window, NULL, 80, 80, WIDTH, HEIGHT, GLFW_DONT_CARE);
        }
        settle();
    }

    /** Minimises the window, where the game stops drawing, and brings it back to the front. */
    void minimise() throws InterruptedException {
        glfwIconifyWindow(window);
        settle();
        glfwRestoreWindow(window);
        settle();
        takeFocus(hwnd);
        settle();
    }

    /** Lets the window system finish a change. */
    private static void settle() throws InterruptedException {
        for (int poll = 0; poll < 10; poll++) {
            glfwPollEvents();
            Thread.sleep(30);
        }
    }

    /** A device image as this window's device makes them. */
    GpuImage image(int imageFormat, int imageWidth, int imageHeight, int usage, int aspect) {
        return new GpuImage(gpu, imageFormat, imageWidth, imageHeight, usage, aspect, aspect);
    }

    /** Acquires the next swapchain image and begins the frame's command buffer. */
    VkCommandBuffer beginFrame() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer index = stack.mallocInt(1);
            ok(streamline.acquireNextImage(gpu.device().address(), swapchain, -1L, acquired, NULL,
                    memAddress(index)));
            image = index.get(0);
        }
        return gpu.begin();
    }

    /** Submits the frame behind the acquire, and waits for the GPU, as one frame in flight does. */
    void submit() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ok(vkEndCommandBuffer(gpu.command()));
            ok(vkResetFences(gpu.device(), gpu.fence()));
            ok(vkQueueSubmit(gpu.queue(), VkSubmitInfo.calloc(stack).sType$Default()
                    .waitSemaphoreCount(1).pWaitSemaphores(stack.longs(acquired))
                    .pWaitDstStageMask(stack.ints(VK_PIPELINE_STAGE_ALL_COMMANDS_BIT))
                    .pCommandBuffers(stack.pointers(gpu.command().address()))
                    .pSignalSemaphores(stack.longs(rendered)), gpu.fence()));
            ok(vkWaitForFences(gpu.device(), gpu.fence(), true, 10_000_000_000L));
        }
    }

    /** Presents the acquired image; the Vulkan result. */
    int present() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int result = streamline.present(gpu.queue().address(), VkPresentInfoKHR.calloc(stack).sType$Default()
                    .pWaitSemaphores(stack.longs(rendered)).swapchainCount(1).pSwapchains(stack.longs(swapchain))
                    .pImageIndices(stack.ints(image)).address());
            glfwPollEvents();
            return result;
        }
    }

    /** Streamline shuts down while the device and instance still live. */
    @Override
    public void close() {
        long device = gpu.device().address();
        streamline.deviceWaitIdle(device);
        frames.stop();
        if (swapchain != NULL) streamline.destroySwapchain(device, swapchain);
        vkDestroySemaphore(gpu.device(), acquired, null);
        vkDestroySemaphore(gpu.device(), rendered, null);
        streamline.destroySurface(gpu.instance().address(), surface);
        streamline.close();
        gpu.close();
        glfwDestroyWindow(window);
        glfwTerminate();
        if (before != NULL) BOOLEAN_OF_POINTER.call(USER.getFunctionAddress("SetForegroundWindow"), before);
    }

    /**
     * Brings {@code target} to the foreground, where alone Frame Generation runs, and returns the window that was
     * there. Windows lets a background process do so only while it shares the foreground thread's input.
     */
    private static long takeFocus(long target) {
        long foreground = POINTER.callWord(USER.getFunctionAddress("GetForegroundWindow"));
        int owner = WINDOW_THREAD.call(USER.getFunctionAddress("GetWindowThreadProcessId"), foreground, NULL);
        int self = NUMBER.call(KERNEL.getFunctionAddress("GetCurrentThreadId"));
        long attach = USER.getFunctionAddress("AttachThreadInput");
        if (foreground != NULL && owner != self) ATTACH.call(attach, owner, self, 1);
        try {
            BOOLEAN_OF_POINTER.call(USER.getFunctionAddress("BringWindowToTop"), target);
            BOOLEAN_OF_POINTER.call(USER.getFunctionAddress("SetForegroundWindow"), target);
        } finally {
            if (foreground != NULL && owner != self) ATTACH.call(attach, owner, self, 0);
        }
        return foreground;
    }

    /** Whether this window has the focus; a person at the desk can take it away. */
    boolean focused() {
        return POINTER.callWord(USER.getFunctionAddress("GetForegroundWindow")) == hwnd;
    }
}
