// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import net.chimera.ChimeraMod;
import net.chimera.config.ChimeraConfig;
import net.chimera.dlss.Dlss;
import net.chimera.dlss.DlssGpu;
import net.chimera.dlss.NativeCall;
import net.chimera.dlss.Ngx;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.Vulkan;
import net.vulkanmod.vulkan.framebuffer.SwapChain;
import org.lwjgl.PointerBuffer;
import org.lwjgl.glfw.GLFWNativeWin32;
import org.lwjgl.glfw.GLFWVulkan;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.Platform;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkInstanceCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPresentInfoKHR;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;
import org.lwjgl.vulkan.VkWin32SurfaceCreateInfoKHR;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.lwjgl.system.APIUtil.apiCreateLibrary;
import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.system.MemoryUtil.memAddress;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_pointer;
import static org.lwjgl.vulkan.VK10.VK_INCOMPLETE;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;

/**
 * NVIDIA DLSS Frame Generation on VulkanMod's swapchain, through Streamline. Streamline starts before the Vulkan
 * instance, and only when the saved setting is on, so a game that never asks for Frame Generation never loads it.
 * Wherever Streamline can't run or fails, VulkanMod's own calls go through plainly.
 */
public final class FrameGeneration {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    static final String NEEDS_RTX_40 = "Frame Generation needs an NVIDIA RTX 40 series or newer graphics card.";
    static final String NEEDS_LIBRARIES = "Frame Generation needs NVIDIA's Streamline libraries.";
    private static final String FAILED = "Frame Generation failed and is off until restart.";
    /** Marks a start that hasn't reached a frame yet, in the libraries' folder. */
    static final String STARTING = "frame-generation.starting";
    /** sl::Result values that rule a machine out. */
    private static final int DRIVER_OUT_OF_DATE = 2;
    private static final int OS_OUT_OF_DATE = 3;
    private static final int HARDWARE_SCHEDULING_OFF = 4;
    private static final int NO_SUPPORTED_ADAPTER = 6;
    private static final int ADAPTER_NOT_SUPPORTED = 7;
    /** sl::DLSSGStatus bits. */
    private static final String[] STATUS = {"the window is too small", "Reflex isn't running",
            "the HDR format isn't supported", "the camera constants are invalid",
            "the back buffer index wasn't asked for"};

    /** One frame's camera and the images Frame Generation reads, each left as it is until the frame is shown. */
    public record Inputs(Streamline.Constants constants, List<Streamline.Tag> tags) {}

    private enum Stage { IDLE, SIMULATING, RENDERING }

    private static FrameGenerationSettings settings = FrameGenerationSettings.DEFAULT;
    private static boolean started;
    /** Streamline from its start until it shuts down or is given up. */
    private static Streamline streamline;
    private static boolean instanceUp;
    /** Whether VulkanMod's device was made through Streamline, which then takes every swapchain call. */
    private static boolean deviceUp;
    private static GenerationSwapchain.Calls calls;
    private static final GenerationSwapchain SWAPCHAIN = new GenerationSwapchain();
    /** For the player; null while Frame Generation can run. */
    private static String unavailable;
    private static boolean failed;
    /** The most frames this GPU generates for each drawn one. */
    private static int maxGenerated = 1;
    private static int frame;
    private static long token;
    private static Stage stage = Stage.IDLE;
    /** Whether this frame's inputs reached Streamline. */
    private static boolean inputs;
    /** The frames generated for each drawn one now; none while off. */
    private static int generating;
    /** The frames Streamline showed for the last drawn one. */
    private static int shown = 1;
    private static boolean reachedFrame;

    private FrameGeneration() {}

    /** Starts Streamline before VulkanMod makes its instance, when the saved setting asks for Frame Generation. */
    public static void start() {
        if (started) return;
        started = true;
        settings = ChimeraConfig.get().frameGeneration();
        if (!settings.enabled()) return;
        Path folder = Dlss.folder();
        unavailable = platformBlock();
        if (unavailable == null && !StreamlineLibraries.ready(folder)) unavailable = NEEDS_LIBRARIES;
        if (unavailable == null && !beginStart(folder)) {
            ChimeraConfig.get().setFrameGeneration(false);
            settings = ChimeraConfig.get().frameGeneration();
            unavailable = "Frame Generation was turned off: the game didn't finish starting with it last time.";
        }
        if (unavailable != null) {
            LOGGER.warn("[chimera] Frame Generation off: {}", unavailable);
            return;
        }
        try {
            Streamline loaded = Streamline.load(folder);
            loaded.init(ChimeraMod.version(), Ngx.PROJECT_ID, Boolean.getBoolean("chimera.streamline.verbose"),
                    null);
            streamline = loaded;
        } catch (RuntimeException failure) {
            failed = true;
            unavailable = FAILED;
            LOGGER.warn("[chimera] Frame Generation off until restart: Streamline won't start: {}",
                    failure.toString());
            finishStart(folder);
        }
    }

    /** Why Streamline can't load in this process at all, for the player; null when it can. */
    private static String platformBlock() {
        if (Platform.get() != Platform.WINDOWS) return "Frame Generation needs Windows.";
        if (Ngx.renderDocLayer()) return "Frame Generation can't run while RenderDoc's Vulkan layer is on.";
        return null;
    }

    /** False when the last start left its mark, so never reached a frame; else leaves this start's mark. */
    static boolean beginStart(Path folder) {
        Path mark = folder.resolve(STARTING);
        try {
            if (Files.deleteIfExists(mark)) return false;
            Files.createFile(mark);
        } catch (IOException unwritable) {
            // without the mark a start that crashes repeats, as it would have before
        }
        return true;
    }

    static void finishStart(Path folder) {
        try {
            Files.deleteIfExists(folder.resolve(STARTING));
        } catch (IOException held) {
            // the next start then takes this one for a crash, and turns the setting off
        }
    }

    /** VulkanMod's vkCreateInstance. */
    public static int createInstance(VkInstanceCreateInfo createInfo, PointerBuffer instanceOut) {
        start();
        if (streamline != null) {
            int result = streamline.createInstance(createInfo.address(), memAddress(instanceOut));
            if (result == VK_SUCCESS) {
                instanceUp = true;
                return result;
            }
            abandon("the instance", "Vulkan result " + result);
        }
        return VK10.vkCreateInstance(createInfo, null, instanceOut);
    }

    /** VulkanMod's glfwCreateWindowSurface: Streamline learns the surface's window from its own version. */
    public static int createSurface(long instance, long window, long surfaceOut) {
        if (streamline != null && instanceUp) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                int result = streamline.createWin32Surface(instance, VkWin32SurfaceCreateInfoKHR.calloc(stack)
                        .sType$Default().hinstance(moduleHandle())
                        .hwnd(GLFWNativeWin32.glfwGetWin32Window(window)).address(), surfaceOut);
                if (result == VK_SUCCESS) return result;
                abandon("the surface", "Vulkan result " + result);
            }
        }
        return GLFWVulkan.nglfwCreateWindowSurface(instance, window, NULL, surfaceOut);
    }

    /** The game executable's module, as GLFW names a surface's owner. */
    private static long moduleHandle() {
        return NativeCall.returningPointer(ffi_type_pointer)
                .callWord(apiCreateLibrary("kernel32").getFunctionAddress("GetModuleHandleW"), NULL);
    }

    /**
     * VulkanMod's vkCreateDevice. Where Frame Generation runs on {@code physical}, Streamline makes the device
     * with its plugins' extensions, features and queues added; otherwise Streamline is shut down for good.
     */
    public static int createDevice(VkPhysicalDevice physical, VkDeviceCreateInfo createInfo,
            PointerBuffer deviceOut) {
        if (streamline != null && instanceUp) {
            int supported = streamline.supported(Streamline.FRAME_GENERATION, physical.address());
            if (supported != Streamline.OK) {
                leave(unsupportedReason(supported, requirements()));
            } else {
                int result = createThroughStreamline(physical, createInfo, deviceOut);
                if (result == VK_SUCCESS) return result;
                abandon("the device", "Vulkan result " + result);
            }
        }
        return VK10.vkCreateDevice(physical, createInfo, null, deviceOut);
    }

    private static int createThroughStreamline(VkPhysicalDevice physical, VkDeviceCreateInfo createInfo,
            PointerBuffer deviceOut) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // Streamline's device creation reads the instance from what its own enumeration saw
            long instance = physical.getInstance().address();
            IntBuffer count = stack.callocInt(1);
            int result = streamline.enumeratePhysicalDevices(instance, memAddress(count), NULL);
            if (result != VK_SUCCESS) return result;
            PointerBuffer devices = stack.mallocPointer(Math.max(1, count.get(0)));
            result = streamline.enumeratePhysicalDevices(instance, memAddress(count), memAddress(devices));
            if (result != VK_SUCCESS && result != VK_INCOMPLETE) return result;
            result = streamline.createDevice(physical.address(), createInfo.address(), memAddress(deviceOut));
            if (result != VK_SUCCESS) return result;
        }
        long device = deviceOut.get(deviceOut.position());
        Streamline active = streamline;
        calls = new GenerationSwapchain.Calls() {
            @Override
            public int create(long info, long swapchainOut) {
                return active.createSwapchain(device, info, swapchainOut);
            }

            @Override
            public void destroy(long swapchain) {
                active.destroySwapchain(device, swapchain);
            }

            @Override
            public int setLoaded(boolean loaded) {
                // options reach only a loaded plugin, and a plugin loads with generation off
                if (!loaded && generating > 0) active.generation(Streamline.GENERATION_OFF, 1);
                generating = 0;
                shown = 1;
                return active.setLoaded(Streamline.FRAME_GENERATION, loaded);
            }
        };
        deviceUp = true;
        applyReflex();
        LOGGER.debug("[chimera] frame generation: Streamline {} runs on {}", StreamlineLibraries.VERSION,
                requirements());
        return VK_SUCCESS;
    }

    private static Streamline.Requirements requirements() {
        try {
            return streamline.requirements(Streamline.FRAME_GENERATION);
        } catch (RuntimeException unknown) {
            return null;
        }
    }

    /** What Streamline's refusal means for the player. */
    static String unsupportedReason(int result, Streamline.Requirements requirements) {
        return switch (result) {
            case DRIVER_OUT_OF_DATE -> requirements == null || requirements.driverRequired().major() == 0
                    ? "Frame Generation needs a newer NVIDIA driver."
                    : "Frame Generation needs NVIDIA driver " + requirements.driverRequired().major() + "."
                            + requirements.driverRequired().minor() + " or newer.";
            case OS_OUT_OF_DATE -> "Frame Generation needs a newer version of Windows.";
            case HARDWARE_SCHEDULING_OFF -> "Frame Generation needs Hardware-accelerated GPU Scheduling, in Windows'"
                    + " graphics settings.";
            case NO_SUPPORTED_ADAPTER, ADAPTER_NOT_SUPPORTED -> NEEDS_RTX_40;
            default -> "Frame Generation can't run here: Streamline says " + Streamline.result(result) + ".";
        };
    }

    /** VulkanMod's vkCreateSwapchainKHR, on an idle device. */
    public static int createSwapchain(VkDevice device, VkSwapchainCreateInfoKHR createInfo, LongBuffer out) {
        if (!deviceUp) return KHRSwapchain.vkCreateSwapchainKHR(device, createInfo, null, out);
        boolean wanted = settings.enabled() && !failed;
        int result = SWAPCHAIN.create(calls, createInfo, memAddress(out), wanted);
        if (wanted && !SWAPCHAIN.loaded()) fail("loading the plugin", lastError());
        LOGGER.debug("[chimera] frame generation: swapchain made, plugin {}",
                SWAPCHAIN.loaded() ? "loaded" : "unloaded");
        return result;
    }

    /** VulkanMod's vkDestroySwapchainKHR. */
    public static void destroySwapchain(VkDevice device, long swapchain) {
        if (deviceUp) {
            SWAPCHAIN.destroy(calls, swapchain);
        } else {
            KHRSwapchain.vkDestroySwapchainKHR(device, swapchain, null);
        }
    }

    /** VulkanMod's vkGetSwapchainImagesKHR. */
    public static int swapchainImages(VkDevice device, long swapchain, IntBuffer count, LongBuffer images) {
        if (!deviceUp) return KHRSwapchain.vkGetSwapchainImagesKHR(device, swapchain, count, images);
        return streamline.swapchainImages(device.address(), swapchain, memAddress(count),
                images == null ? NULL : memAddress(images));
    }

    /** VulkanMod's vkAcquireNextImageKHR. */
    public static int acquire(VkDevice device, long swapchain, long timeout, long semaphore, long fence,
            IntBuffer index) {
        if (!deviceUp) return KHRSwapchain.vkAcquireNextImageKHR(device, swapchain, timeout, semaphore, fence, index);
        return streamline.acquireNextImage(device.address(), swapchain, timeout, semaphore, fence,
                memAddress(index));
    }

    /** VulkanMod's vkDeviceWaitIdle: Streamline first flushes the frames it still holds. */
    public static int waitIdle(VkDevice device) {
        return deviceUp ? streamline.deviceWaitIdle(device.address()) : VK10.vkDeviceWaitIdle(device);
    }

    /** The start of the game's frame: Reflex's wait, then the simulation. */
    public static void frameStart() {
        if (deviceUp) beginFrame();
    }

    private static void beginFrame() {
        token = streamline.frameToken(++frame);
        inputs = false;
        stage = Stage.IDLE;
        if (token == NULL) return;
        streamline.reflexSleep(token);
        streamline.marker(Streamline.MARKER_SIMULATION_START, token);
        stage = Stage.SIMULATING;
    }

    /** The game's ticks are done and its drawing starts. */
    public static void renderStart() {
        if (!deviceUp || stage != Stage.SIMULATING) return;
        streamline.marker(Streamline.MARKER_SIMULATION_END, token);
        streamline.marker(Streamline.MARKER_RENDER_SUBMIT_START, token);
        stage = Stage.RENDERING;
    }

    /** Whether this frame's inputs would be used: the plugin owns the swapchain and none came yet. */
    public static boolean wantsInputs() {
        return deviceUp && SWAPCHAIN.loaded() && settings.enabled() && !failed && !inputs
                && stage == Stage.RENDERING;
    }

    /** Hands Streamline this frame's camera and images, once, while {@code command} records the frame. */
    public static void inputs(VkCommandBuffer command, Inputs frameInputs) {
        if (!wantsInputs()) return;
        int result = streamline.setConstants(token, frameInputs.constants());
        if (result == Streamline.OK) result = streamline.tag(token, command.address(), frameInputs.tags());
        if (result != Streamline.OK) {
            fail("the frame's inputs", Streamline.result(result) + lastError());
            return;
        }
        inputs = true;
    }

    /** VulkanMod's vkQueuePresentKHR, with Reflex's markers around it; frames generate only with inputs. */
    public static int present(VkQueue queue, VkPresentInfoKHR presentInfo) {
        if (!deviceUp) return KHRSwapchain.vkQueuePresentKHR(queue, presentInfo);
        // a present outside the game's loop still gets a frame of its own
        if (stage == Stage.IDLE) beginFrame();
        renderStart();
        follow();
        if (token != NULL) {
            streamline.marker(Streamline.MARKER_RENDER_SUBMIT_END, token);
            streamline.marker(Streamline.MARKER_PRESENT_START, token);
        }
        int result = streamline.present(queue.address(), presentInfo.address());
        if (token != NULL) streamline.marker(Streamline.MARKER_PRESENT_END, token);
        stage = Stage.IDLE;
        if (result == VK_SUCCESS) afterPresent();
        return result;
    }

    /** Turns generation on for a frame with inputs and off for one without, such as a menu's. */
    private static void follow() {
        if (!SWAPCHAIN.loaded()) return;
        int wanted = settings.enabled() && !failed && inputs && !vsync() ? settings.generatedFrames(maxGenerated)
                : 0;
        if (wanted == generating) return;
        int result = streamline.generation(wanted > 0 ? Streamline.GENERATION_ON : Streamline.GENERATION_OFF,
                Math.max(1, wanted));
        if (result != Streamline.OK) {
            fail("the Frame Generation options", Streamline.result(result) + lastError());
            return;
        }
        if (generating == 0) {
            LOGGER.info("[chimera] Frame Generation on: {}x, Reflex {}", wanted + 1, settings.reflexInUse());
        } else if (wanted == 0) {
            LOGGER.debug("[chimera] frame generation: paused");
        }
        generating = wanted;
    }

    private static boolean vsync() {
        SwapChain host = Vulkan.getSwapChain();
        return host != null && host.isVsync();
    }

    private static void afterPresent() {
        if (!reachedFrame) {
            reachedFrame = true;
            finishStart(Dlss.folder());
        }
        if (generating == 0 || !SWAPCHAIN.loaded()) return;
        Streamline.GenerationState state = streamline.generationState();
        if (state == null) return;
        maxGenerated = Math.max(1, state.maxFramesToGenerate());
        shown = Math.max(1, state.framesPresented());
        if (state.status() != 0) fail("Frame Generation", status(state.status()));
    }

    /** sl::DLSSGStatus in words. */
    static String status(int bits) {
        StringBuilder words = new StringBuilder();
        for (int bit = 0; bit < Integer.SIZE; bit++) {
            if ((bits & 1 << bit) == 0) continue;
            if (!words.isEmpty()) words.append(", ");
            words.append(bit < STATUS.length ? STATUS[bit] : "status bit " + bit);
        }
        return words.toString();
    }

    /** Takes the Performance page's settings; Streamline itself starts and stops only with the game. */
    public static void configure(FrameGenerationSettings next) {
        FrameGenerationSettings previous = settings;
        settings = next;
        if (!deviceUp) return;
        if (next.reflexInUse() != previous.reflexInUse()) applyReflex();
        // the plugin loads and unloads with a new swapchain
        if (next.enabled() != previous.enabled()) Renderer.scheduleSwapChainUpdate();
    }

    private static void applyReflex() {
        int result = streamline.reflexMode(settings.reflexInUse().value);
        if (result != Streamline.OK) {
            LOGGER.debug("[chimera] frame generation: Reflex options failed: {}", Streamline.result(result));
        }
    }

    /** The player's settings as they stand. */
    public static FrameGenerationSettings settings() {
        if (!started) settings = ChimeraConfig.get().frameGeneration();
        return settings;
    }

    /** Why Frame Generation can't run on this machine, for the player; null when it can, a restart away or not. */
    public static String unavailable() {
        if (unavailable != null || streamline != null) return unavailable;
        String block = platformBlock();
        if (block != null) return block;
        DlssGpu gpu = Dlss.gpu();
        if (gpu == null || !gpu.fp8()) return NEEDS_RTX_40;
        return StreamlineLibraries.ready(Dlss.folder()) ? null : NEEDS_LIBRARIES;
    }

    /** Whether Frame Generation waits only for NVIDIA's libraries. */
    public static boolean needsLibraries() {
        return NEEDS_LIBRARIES.equals(unavailable());
    }

    /** Whether the setting is on but Streamline, which starts only with the game, isn't running. */
    public static boolean needsRestart() {
        return settings().enabled() && streamline == null && !failed && unavailable() == null;
    }

    /** The frames shown for each drawn one now; one while no frames generate. */
    public static int multiplier() {
        return generating > 0 ? shown : 1;
    }

    /** The most frames this GPU shows for each drawn one, once Streamline has said; else NVIDIA's least. */
    public static int maxMultiplier() {
        return maxGenerated + 1;
    }

    /** Whether the game presents through Streamline. */
    public static boolean active() {
        return deviceUp;
    }

    /** Whether frames generate now. */
    public static boolean running() {
        return generating > 0;
    }

    /** Whether Frame Generation failed this session, which keeps it off until restart. */
    public static boolean failed() {
        return failed;
    }

    /** Frame Generation off until restart after {@code step} failed; a new swapchain unloads the plugin. */
    private static void fail(String step, String detail) {
        if (failed) return;
        failed = true;
        unavailable = FAILED;
        LOGGER.warn("[chimera] Frame Generation off until restart: {} failed: {}", step, detail);
        if (deviceUp) Renderer.scheduleSwapChainUpdate();
    }

    private static String lastError() {
        String error = StreamlineLog.INSTANCE.lastError();
        return error == null ? "" : " (" + error + ")";
    }

    /** Streamline can't run on this machine: shut it down, and say why. */
    private static void leave(String reason) {
        unavailable = reason;
        LOGGER.warn("[chimera] Frame Generation off: {}", reason);
        close();
    }

    /** Streamline failed before the device was made: shut it down, off until restart. */
    private static void abandon(String step, String detail) {
        failed = true;
        unavailable = FAILED;
        LOGGER.warn("[chimera] Frame Generation off until restart: {} failed: {}{}", step, detail, lastError());
        close();
    }

    /** Shuts Streamline down at VulkanMod's teardown, once the swapchain is gone and before the device goes. */
    public static void shutdown() {
        close();
    }

    private static void close() {
        Streamline closing = streamline;
        streamline = null;
        instanceUp = false;
        deviceUp = false;
        generating = 0;
        stage = Stage.IDLE;
        if (closing == null) return;
        try {
            closing.close();
        } catch (RuntimeException failure) {
            LOGGER.debug("[chimera] frame generation: Streamline's shutdown failed", failure);
        }
        finishStart(closing.folder);
    }
}
