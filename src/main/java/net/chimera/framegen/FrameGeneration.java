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

import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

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
    static final String NEEDS_LIBRARIES = "Frame Generation and Reflex need NVIDIA's Streamline libraries.";
    private static final String NEEDS_NVIDIA = "Reflex needs an NVIDIA graphics card.";
    private static final String NO_REFLEX = "Reflex can't run on this graphics card or driver.";
    private static final String FAILED = "Frame Generation failed and is off until restart.";
    private static final String REFLEX_FAILED = "Reflex failed and is off until restart.";
    /** sl::Result values that rule a machine out. */
    private static final int DRIVER_OUT_OF_DATE = 2;
    private static final int OS_OUT_OF_DATE = 3;
    private static final int HARDWARE_SCHEDULING_OFF = 4;
    private static final int NO_SUPPORTED_ADAPTER = 6;
    private static final int ADAPTER_NOT_SUPPORTED = 7;
    /** sl::DLSSGStatus::eFailResolutionTooLow: no fault, the window is under Streamline's least size. */
    private static final int TOO_SMALL = 1;
    /** Presents in a row a bad status may last before it counts as a failure, as one-offs do come. */
    static final int STATUS_PATIENCE = 30;
    /** sl::DLSSGStatus bits. */
    private static final String[] STATUS = {"the window is too small", "Reflex isn't running",
            "the HDR format isn't supported", "the camera constants are invalid",
            "the back buffer index wasn't asked for"};

    /** One frame's camera and the images Frame Generation reads, each left as it is until the frame is shown. */
    public record Inputs(Streamline.Constants constants, List<Streamline.Tag> tags) {}

    private static FrameGenerationSettings settings = FrameGenerationSettings.DEFAULT;
    private static boolean started;
    /** Streamline from its start until it shuts down or is given up. */
    private static Streamline streamline;
    private static boolean instanceUp;
    /** Whether VulkanMod's device was made through Streamline, which then takes every swapchain call. */
    private static boolean deviceUp;
    private static GenerationSwapchain.Calls calls;
    private static final GenerationSwapchain SWAPCHAIN = new GenerationSwapchain();
    /** Why Streamline, once tried this session, gave up, for the player; else null. */
    private static String unavailable;
    /** What stood in the way when last asked, with Streamline not running; null for nothing. */
    private static String blocked;
    /** As {@link #unavailable} and {@link #blocked}, for Reflex, which runs on more GPUs. */
    private static String reflexDown;
    private static String reflexBlocked;
    /** Whether this device's GPU generates frames; Reflex alone runs where it doesn't. */
    private static boolean generationUp;
    /** For the player, once the start guard has turned the setting off this session. */
    private static String turnedOff;
    private static boolean failed;
    /** The game's frames through Streamline, while the device is its. */
    private static GenerationFrames frames;
    private static StartGuard guard;
    /** Whether Streamline has presented a frame, and a generated one, this session. */
    private static boolean presented;
    private static boolean generated;
    /** Presents in a row with a bad status. */
    private static int badStatus;
    private static final long LATENCY_EVERY_NANOS = 250_000_000L;
    private static long latencyAt;
    private static String latency = "";
    /** Whether Streamline found the window too small to generate for; a new swapchain may fit. */
    private static boolean tooSmall;

    private FrameGeneration() {}

    /** Starts Streamline before VulkanMod makes its instance, when a saved setting asks for it. */
    public static void start() {
        if (started) return;
        started = true;
        settings = ChimeraConfig.get().frameGeneration();
        if (!settings.wantsStreamline()) return;
        Path folder = Dlss.folder();
        blocked = platformBlock();
        if (blocked == null && !StreamlineLibraries.ready(folder)) blocked = NEEDS_LIBRARIES;
        reflexBlocked = blocked;
        if (blocked != null) {
            // nothing was tried: the page asks again, as the libraries may arrive this session
            LOGGER.warn("[chimera] Streamline not started: {}", blocked);
            return;
        }
        guard = new StartGuard(folder);
        if (!guard.begin()) {
            // the player may turn it on again; that start then has no mark against it
            ChimeraConfig.get().setFrameGeneration(false);
            ChimeraConfig.get().setReflex(ReflexMode.OFF);
            settings = ChimeraConfig.get().frameGeneration();
            turnedOff = "Frame Generation and Reflex were turned off: the game closed unexpectedly while they"
                    + " were starting.";
            LOGGER.warn("[chimera] {}", turnedOff);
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
            reflexDown = REFLEX_FAILED;
            LOGGER.warn("[chimera] Frame Generation and Reflex off until restart: Streamline won't start: {}",
                    failure.toString());
            guard.follow(false);
        }
    }

    /** Why Streamline can't load in this process at all, for the player; null when it can. */
    private static String platformBlock() {
        if (Platform.get() != Platform.WINDOWS) return "Frame Generation and Reflex need Windows.";
        if (Ngx.renderDocLayer()) {
            return "Frame Generation and Reflex can't run while RenderDoc's Vulkan layer is on.";
        }
        return null;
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
            int supported = streamline.supported(Streamline.FRAME_GENERATION, physical);
            String noGeneration = supported == Streamline.OK ? null : unsupportedReason(supported, requirements());
            if (noGeneration != null && !reflexAlone(physical)) {
                leave(noGeneration, settings.reflex() == ReflexMode.OFF ? null : NO_REFLEX);
            } else {
                int result = createThroughStreamline(physical, createInfo, deviceOut, noGeneration);
                if (result == VK_SUCCESS) return result;
                abandon("the device", "Vulkan result " + result);
            }
        }
        return VK10.vkCreateDevice(physical, createInfo, null, deviceOut);
    }

    /** Whether Streamline stays for Reflex on a GPU that generates no frames: asked for, and supported there. */
    private static boolean reflexAlone(VkPhysicalDevice physical) {
        return settings.reflex() != ReflexMode.OFF
                && streamline.supported(Streamline.REFLEX, physical) == Streamline.OK;
    }

    private static int createThroughStreamline(VkPhysicalDevice physical, VkDeviceCreateInfo createInfo,
            PointerBuffer deviceOut, String noGeneration) {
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
        GenerationFrames game = new GenerationFrames(active);
        frames = game;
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
            public void stop() {
                if (game.generating() == 0) return;
                game.stop();
                // the frames Streamline still holds go out before the swapchain changes
                active.deviceWaitIdle(device);
            }

            @Override
            public int setLoaded(boolean loaded) {
                // a GPU that generates no frames has no plugin to load or unload
                if (!generationUp) return Streamline.OK;
                // unloaded for good: what generation kept through its pauses goes too
                if (!loaded) active.freeResources();
                return active.setLoaded(Streamline.FRAME_GENERATION, loaded);
            }
        };
        deviceUp = true;
        generationUp = noGeneration == null;
        if (!generationUp) {
            unavailable = noGeneration;
            if (settings.enabled()) LOGGER.warn("[chimera] Frame Generation off: {}", noGeneration);
        }
        startPlugins(active);
        return VK_SUCCESS;
    }

    /** A plugin that failed to start on the device is gone, whatever Streamline said of the GPU before. */
    private static void startPlugins(Streamline active) {
        List<String> missing = active.missingReflexFunctions();
        if (!missing.isEmpty()) {
            // Frame Generation needs Reflex, so both are off
            reflexDown = REFLEX_FAILED;
            fail("starting Reflex", "Streamline has no " + missing + lastError());
            return;
        }
        applyReflex();
        LOGGER.debug("[chimera] frame generation: Streamline {} runs on {}", StreamlineLibraries.VERSION,
                requirements());
        if (generationUp) missing = active.missingGenerationFunctions();
        if (!missing.isEmpty()) {
            fail("starting Frame Generation", "Streamline has no " + missing + lastError());
        } else if (generationUp) {
            // known from here, so the settings offer every multiplier before a frame has generated
            frames.learnMax();
            if (frames.maxKnown()) ChimeraConfig.get().rememberFrameGenerationMost(frames.maxGenerated() + 1);
        }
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
        boolean wanted = settings.enabled() && generationUp && !failed;
        tooSmall = false;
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
        if (deviceUp) frames.start();
    }

    /** The game's ticks are done and its drawing starts. */
    public static void renderStart() {
        if (deviceUp) frames.renderStart();
    }

    /** Whether this frame's inputs would be used: frames may generate, and none came yet. */
    public static boolean wantsInputs() {
        return mayGenerate() && frames.wantsInputs();
    }

    /** Whether the plugin owns the swapchain and nothing keeps it from generating into it. */
    private static boolean mayGenerate() {
        return deviceUp && SWAPCHAIN.loaded() && settings.enabled() && !failed && !tooSmall && !vsync();
    }

    /** Hands Streamline this frame's camera and images, once, while {@code command} records the frame. */
    public static void inputs(VkCommandBuffer command, Inputs frameInputs) {
        if (!wantsInputs()) return;
        int result = frames.inputs(command.address(), frameInputs.constants(), frameInputs.tags());
        if (result != Streamline.OK) fail("the frame's inputs", Streamline.result(result) + lastError());
    }

    /** The interface's mask for the frame whose inputs went earlier; throws when Streamline won't take it. */
    public static void interfaceMask(VkCommandBuffer command, Streamline.Tag mask) {
        if (!deviceUp) return;
        int result = frames.tagLate(command.address(), mask);
        if (result != Streamline.OK) throw new IllegalStateException(Streamline.result(result) + lastError());
    }

    /** The frame's inputs couldn't be made: Frame Generation is off until restart. */
    public static void inputsFailed(RuntimeException failure) {
        LOGGER.debug("[chimera] frame generation: inputs failed", failure);
        fail("the frame's inputs", failure.toString());
    }

    /** Whether Frame Generation reads the world's motion, so the world should write it. */
    public static boolean usesMotion() {
        return deviceUp && settings.enabled() && !failed;
    }

    /** VulkanMod's vkQueuePresentKHR, with Reflex's markers around it; frames generate only with inputs. */
    public static int present(VkQueue queue, VkPresentInfoKHR presentInfo) {
        if (!deviceUp) return KHRSwapchain.vkQueuePresentKHR(queue, presentInfo);
        int before = frames.generating();
        int options = frames.beforePresent(mayGenerate() ? settings.multiplier() - 1 : 0);
        if (options != Streamline.OK) {
            fail("the Frame Generation options", Streamline.result(options) + lastError());
        } else if (before == 0 && frames.generating() > 0) {
            LOGGER.debug("[chimera] frame generation: {}x, Reflex {}", frames.generating() + 1, reflexMode());
        }
        guard.follow(risky());
        int result = streamline.present(queue.address(), presentInfo.address());
        int status = frames.afterPresent();
        followStatus(status);
        boolean shown = result == VK_SUCCESS || result == KHRSwapchain.VK_SUBOPTIMAL_KHR;
        if (shown) presented = true;
        if (shown && status == 0 && frames.shown() > 1 && !generated) {
            generated = true;
            LOGGER.info("[chimera] Frame Generation on: {}x, Reflex {}", frames.shown(), reflexMode());
        }
        guard.follow(risky());
        return result;
    }

    /** Streamline's status after a present: a window too small pauses generation, a fault that lasts fails it. */
    private static void followStatus(int status) {
        if ((status & TOO_SMALL) != 0 && !tooSmall) {
            tooSmall = true;
            LOGGER.debug("[chimera] frame generation: the window is too small");
        }
        // a frame without generation has no status, and says nothing of the ones with
        if (frames.generating() > 0) badStatus = (status & ~TOO_SMALL) == 0 ? 0 : badStatus + 1;
        if (badStatus >= STATUS_PATIENCE) fail("Frame Generation", status(status & ~TOO_SMALL));
    }

    private static boolean risky() {
        return risky(presented, frames.generating() > 0, generated);
    }

    /** Whether a crash now would be Streamline's: before its first present, or its first generated frame. */
    static boolean risky(boolean presented, boolean asked, boolean generated) {
        return !presented || asked && !generated;
    }

    /** Ahead of a fullscreen change: generation stops and its frames go out before the window changes. */
    public static void windowChanging() {
        if (deviceUp) calls.stop();
    }

    private static boolean vsync() {
        SwapChain host = Vulkan.getSwapChain();
        return host != null && host.isVsync();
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
        ReflexMode before = reflexMode();
        settings = next;
        if (!deviceUp) return;
        if (reflexMode() != before) applyReflex();
        // the plugin loads and unloads with a new swapchain
        if (next.enabled() != previous.enabled()) Renderer.scheduleSwapChainUpdate();
    }

    private static void applyReflex() {
        if (reflexDown != null) return;
        ReflexMode mode = reflexMode();
        int result = streamline.reflexMode(mode.value);
        if (result != Streamline.OK) {
            LOGGER.debug("[chimera] frame generation: Reflex options failed: {}", Streamline.result(result));
        } else if (!settings.enabled()) {
            LOGGER.info("[chimera] Reflex {}", mode);
        }
    }

    /** Reflex as it runs: Frame Generation holds it on only where frames can generate. */
    private static ReflexMode reflexMode() {
        return generationUp ? settings.reflexInUse() : settings.reflex();
    }

    /** The player's settings as they stand. */
    public static FrameGenerationSettings settings() {
        if (!started) settings = ChimeraConfig.get().frameGeneration();
        return settings;
    }

    /**
     * Why Frame Generation can't run, for the player; null when it can, a restart away or not. Asked afresh while
     * Streamline isn't running, as the libraries may have arrived since.
     */
    public static String unavailable() {
        if (unavailable != null || streamline != null) return unavailable;
        blocked = block();
        return blocked;
    }

    private static String block() {
        String block = platformBlock();
        if (block != null) return block;
        DlssGpu gpu = Dlss.gpu();
        if (gpu == null || !gpu.fp8()) return NEEDS_RTX_40;
        return StreamlineLibraries.ready(Dlss.folder()) ? null : NEEDS_LIBRARIES;
    }

    /** That the start guard turned the setting off this session, for the player; else null. */
    public static String turnedOff() {
        return turnedOff;
    }

    /** Whether Frame Generation waits only for NVIDIA's libraries. */
    public static boolean needsLibraries() {
        return NEEDS_LIBRARIES.equals(unavailable()) || NEEDS_LIBRARIES.equals(reflexUnavailable());
    }

    /** As {@link #unavailable}, for Reflex, which needs no RTX 40. */
    public static String reflexUnavailable() {
        if (reflexDown != null || streamline != null) return reflexDown;
        reflexBlocked = reflexBlock();
        return reflexBlocked;
    }

    private static String reflexBlock() {
        String block = platformBlock();
        if (block != null) return block;
        if (Dlss.gpu() == null) return NEEDS_NVIDIA;
        return StreamlineLibraries.ready(Dlss.folder()) ? null : NEEDS_LIBRARIES;
    }

    /** Reflex's state in a word or two, for F3, while it is on without Frame Generation. */
    public static String reflexStatus() {
        if (reflexDown != null) return "off";
        if (deviceUp) return (reflexMode() == ReflexMode.BOOST ? "boost" : "on") + latency();
        return reflexBlocked != null ? "off" : "restart to turn on";
    }

    /**
     * What the driver timed of recent frames, for F3: the mean from the simulation's start to the GPU's last work,
     * asked a few times a second. Empty until the driver has timed a frame.
     */
    private static String latency() {
        long now = System.nanoTime();
        if (now - latencyAt >= LATENCY_EVERY_NANOS) {
            latencyAt = now;
            Streamline.ReflexLatency timed = reflexDown == null ? streamline.reflexLatency() : null;
            latency = timed == null || timed.frames() == 0 ? ""
                    : String.format(Locale.ROOT, ", %.1f ms", timed.meanMicros() / 1000.0);
        }
        return latency;
    }

    /** Frame Generation's state in a few words, for F3, while the setting is on; {@code pack} for a loaded one. */
    public static String status(boolean pack) {
        String reflex = reflexMode() == ReflexMode.BOOST ? "boost" : "on";
        if (running()) return multiplier() + "x, Reflex " + reflex + latency();
        if (failed) return "failed";
        if (unavailable != null) return "off";
        if (!deviceUp) return blocked != null ? "off" : "restart to turn on";
        if (tooSmall) return "waiting, the window is too small";
        if (vsync()) return "waiting, VSync is on";
        return pack ? "waiting" : "waiting for a shader pack";
    }

    /** The frames shown for each drawn one now; one while no frames generate. */
    public static int multiplier() {
        return frames == null ? 1 : frames.shown();
    }

    /** The most frames this GPU shows for each drawn one, once Streamline has said; else NVIDIA's least. */
    public static int maxMultiplier() {
        return frames == null ? FrameGenerationSettings.MIN_MULTIPLIER : frames.maxGenerated() + 1;
    }

    /** Whether Streamline has said how many frames this GPU generates, which it does once frames generate. */
    public static boolean maxMultiplierKnown() {
        return frames != null && frames.maxKnown();
    }

    /** Whether the game presents through Streamline. */
    public static boolean active() {
        return deviceUp;
    }

    /** Whether frames generate now. */
    public static boolean running() {
        return frames != null && frames.generating() > 0;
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
    private static void leave(String reason, String reflexReason) {
        unavailable = reason;
        reflexDown = reflexReason;
        LOGGER.warn("[chimera] Streamline shut down: {}", reason);
        close();
    }

    /** Streamline failed before the device was made: shut it down, off until restart. */
    private static void abandon(String step, String detail) {
        failed = true;
        unavailable = FAILED;
        reflexDown = REFLEX_FAILED;
        LOGGER.warn("[chimera] Frame Generation and Reflex off until restart: {} failed: {}{}", step, detail,
                lastError());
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
        frames = null;
        if (closing == null) return;
        try {
            closing.close();
        } catch (RuntimeException failure) {
            LOGGER.debug("[chimera] frame generation: Streamline's shutdown failed", failure);
        }
        guard.follow(false);
    }
}
