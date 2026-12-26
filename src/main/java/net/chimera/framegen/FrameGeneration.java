// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import net.chimera.ChimeraMod;
import net.chimera.config.ChimeraConfig;
import net.chimera.dlss.Dlss;
import net.chimera.dlss.DlssGpu;
import net.chimera.dlss.NativeCall;
import net.chimera.dlss.Ngx;
import net.chimera.fsr.Fsr;
import net.chimera.fsr.Fsr4Device;
import net.chimera.fsr.FsrGame;
import net.chimera.fsr.FsrGenerator;
import net.chimera.fsr.FsrLibraries;
import net.chimera.fsr.FsrVersion;
import net.chimera.render.ChimeraDevice;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.Vulkan;
import net.vulkanmod.vulkan.device.DeviceManager;
import net.vulkanmod.vulkan.queue.Queue;
import net.vulkanmod.vulkan.texture.VulkanImage;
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

import static org.lwjgl.system.APIUtil.apiCreateLibrary;
import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.system.MemoryUtil.memAddress;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_pointer;
import static org.lwjgl.vulkan.VK10.VK_INCOMPLETE;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;

/**
 * Frame generation on VulkanMod's swapchain, by the vendor whose the saved setting says as the game starts: each needs
 * the device made its own way. NVIDIA's goes through Streamline, which starts before the Vulkan instance; AMD's only
 * needs a few queues more. Where one can't run or fails, VulkanMod's own calls go through.
 */
public final class FrameGeneration {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    static final String NEEDS_RTX_40 = "Needs an NVIDIA RTX 40 series card or newer.";
    static final String NEEDS_LIBRARIES = "Needs NVIDIA's Streamline libraries.";
    private static final String NEEDS_NVIDIA = "Needs an NVIDIA graphics card.";
    private static final String NEEDS_FSR_LIBRARIES = "Needs AMD's FSR libraries.";
    private static final String NO_REFLEX = "Can't run on this graphics card or driver.";
    private static final String FAILED = "Failed. Off until restart.";
    private static final String TURNED_OFF = "Turned off: the game closed unexpectedly while it started.";
    /** sl::Result values that rule a machine out. */
    private static final int DRIVER_OUT_OF_DATE = 2;
    private static final int OS_OUT_OF_DATE = 3;
    private static final int HARDWARE_SCHEDULING_OFF = 4;
    private static final int NO_SUPPORTED_ADAPTER = 6;
    private static final int ADAPTER_NOT_SUPPORTED = 7;

    private static FrameGenerationSettings settings = FrameGenerationSettings.DEFAULT;
    private static boolean started;
    /** Streamline from its start until it shuts down or is given up. */
    private static Streamline streamline;
    /** Why Streamline, once tried this session, gave up, for the player; else null. */
    private static String unavailable;
    /** As {@link #unavailable}, for AMD's. */
    private static String fsrDown;
    /** Whether the device is to be made for AMD's. */
    private static boolean fsrStarts;
    /** As {@link #unavailable}, for Reflex, which runs on more GPUs. */
    private static String reflexDown;
    /** Whether this device's GPU generates frames; Reflex alone runs where it doesn't. */
    private static boolean generationUp;
    /** For the player, once the start guard has turned Frame Generation off this session, and Reflex. */
    private static String turnedOff;
    private static String reflexTurnedOff;
    private static boolean failed;
    /** What takes the swapchain's calls in Vulkan's place, once the device is made for it; else null. */
    private static FrameGenerator generator;
    /** The same, where it is NVIDIA's. */
    private static StreamlineGenerator nvidia;
    /** AMD's, from the device's request on; {@link #generator} is the same once the device stands. */
    private static FsrGenerator amd;
    private static long sleptNanos;
    private static StartGuard guard;
    /** Whether what the start mark guards has presented a frame, and a generated one. */
    private static boolean presented;
    private static boolean generated;
    private static final PresentRate RATE = new PresentRate();

    private FrameGeneration() {}

    /** Starts Streamline, or readies AMD's, before VulkanMod makes its instance, when a saved setting asks for it. */
    public static void start() {
        if (started) return;
        started = true;
        settings = ChimeraConfig.get().frameGeneration();
        if (settings.method() == FrameGenerationMethod.FSR) {
            startFsr();
            return;
        }
        if (!settings.wantsStreamline()) return;
        Path folder = Dlss.folder();
        String blocked = platformBlock();
        if (blocked == null && !StreamlineLibraries.ready(folder)) blocked = NEEDS_LIBRARIES;
        if (blocked != null) {
            // nothing was tried: the page asks again, as the libraries may arrive this session
            LOGGER.warn("[chimera] Streamline not started: {}", blocked);
            return;
        }
        guard = new StartGuard(folder.resolve("frame-generation.starting"));
        if (!guard.begin()) {
            // the player may turn it on again; that start then has no mark against it
            ChimeraConfig.get().setFrameGeneration(FrameGenerationMethod.OFF);
            ChimeraConfig.get().setReflex(ReflexMode.OFF);
            settings = ChimeraConfig.get().frameGeneration();
            turnedOff = reflexTurnedOff = TURNED_OFF;
            LOGGER.warn("[chimera] Frame Generation and Reflex turned off: the game closed while they started");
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
            reflexDown = FAILED;
            LOGGER.warn("[chimera] Frame Generation and Reflex off until restart: Streamline won't start: {}",
                    failure.toString());
            guard.follow(false);
        }
    }

    /** Has the device made for AMD's, unless something stands against it; its library loads with the swapchain. */
    private static void startFsr() {
        String blocked = fsrBlock();
        if (blocked != null) {
            LOGGER.warn("[chimera] AMD FSR Frame Generation not started: {}", blocked);
            return;
        }
        guard = new StartGuard(Fsr.folder().resolve("frame-generation.starting"));
        if (!guard.begin()) {
            standDown(ChimeraConfig.get(), guard.left());
            settings = ChimeraConfig.get().frameGeneration();
            turnedOff = Fsr.closedOn(guard.left());
            LOGGER.warn("[chimera] AMD FSR Frame Generation turned off: the game closed while it started, running"
                    + " '{}'", guard.left());
            return;
        }
        fsrStarts = true;
    }

    /** Off after a start that took the game down with {@code running}, and on FSR 3.1 next where that was FSR 4. */
    public static void standDown(ChimeraConfig config, String running) {
        config.setFrameGeneration(FrameGenerationMethod.OFF);
        if (Fsr.blamesFsr4(running)) config.setFrameGenerationFsrVersion(FsrVersion.FSR3);
    }

    /** AMD's {@code part} is about to run {@code version}, which is marked until it has shown its frames. */
    private static void starts(String part, String version) {
        if (!guard.start(part, version)) return;
        presented = false;
        generated = false;
    }

    /** Whether the device is to be made for AMD's FSR 4 generator, as the saved choice could run it. */
    public static boolean startsFsr4() {
        return fsrStarts && settings.fsrVersion() != FsrVersion.FSR3;
    }

    /** Why AMD's can't start here, for the player; null when it can. */
    private static String fsrBlock() {
        String blocked = platformBlock();
        return blocked != null || FsrLibraries.findFrames() ? blocked : NEEDS_FSR_LIBRARIES;
    }

    /** Why neither vendor's can start in this process, for the player; null when they can. */
    private static String platformBlock() {
        if (Platform.get() != Platform.WINDOWS) return "Needs Windows.";
        if (Ngx.renderDocLayer()) return "Can't run with RenderDoc's Vulkan layer on.";
        return null;
    }

    /** VulkanMod's vkCreateInstance. */
    public static int createInstance(VkInstanceCreateInfo createInfo, PointerBuffer instanceOut) {
        start();
        if (streamline != null) {
            int result = streamline.createInstance(createInfo.address(), memAddress(instanceOut));
            if (result == VK_SUCCESS) return result;
            abandon("the instance", "Vulkan result " + result);
        }
        return VK10.vkCreateInstance(createInfo, null, instanceOut);
    }

    /** VulkanMod's glfwCreateWindowSurface: Streamline learns the surface's window from its own version. */
    public static int createSurface(long instance, long window, long surfaceOut) {
        if (streamline != null) {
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
     * Adds to {@code info} what AMD's needs of the device, where it starts; whether that is anything. {@code stack}
     * must outlast vkCreateDevice.
     */
    public static boolean extendDevice(VkPhysicalDevice physical, VkDeviceCreateInfo info, MemoryStack stack) {
        if (!fsrStarts) return false;
        guard.hold(Fsr4Device.readyForFrames() ? Fsr.DEVICE_MARK : "the device");
        FsrGenerator.Host host = new FsrGenerator.Host(() -> FsrGame.of(Vulkan.getVkDevice(),
                DeviceManager.getGraphicsQueue().queue().address(), Queue.getQueueFamilies().graphicsFamily),
                () -> settings.fsrVersion(), FrameGeneration::starts);
        if (ChimeraDevice.dynamicRendering()) {
            amd = FsrGenerator.prepare(host, Fsr.folder(), physical, info, Vulkan.getSurface(), stack);
        }
        if (amd != null) return true;
        fsrDown = "Needs a newer graphics driver.";
        LOGGER.warn("[chimera] AMD FSR Frame Generation off: the driver has too few queues or no timeline semaphores");
        return false;
    }

    /** The driver made no device with {@link #extendDevice}'s part, and is asked for one without. */
    public static void deviceRefused(int result) {
        if (amd == null) return;
        amd = null;
        fsrDown = FAILED;
        LOGGER.warn("[chimera] AMD FSR Frame Generation off until restart: the driver refused a device with its queues,"
                + " Vulkan result {}", result);
    }

    /**
     * VulkanMod's vkCreateDevice. Where Frame Generation runs on {@code physical}, Streamline makes the device
     * with its plugins' extensions, features and queues added; otherwise Streamline is shut down for good.
     */
    public static int createDevice(VkPhysicalDevice physical, VkDeviceCreateInfo createInfo,
            PointerBuffer deviceOut) {
        if (streamline != null) {
            int supported = streamline.supported(Streamline.FRAME_GENERATION, physical);
            String noGeneration = supported == Streamline.OK ? null : unsupportedReason(supported, driverRequired());
            if (noGeneration != null && !reflexAlone(physical)) {
                leave(noGeneration, settings.reflex() == ReflexMode.OFF ? null : NO_REFLEX);
            } else {
                int result = createThroughStreamline(physical, createInfo, deviceOut, noGeneration);
                if (result == VK_SUCCESS) return result;
                abandon("the device", "Vulkan result " + result);
            }
        }
        int result = VK10.vkCreateDevice(physical, createInfo, null, deviceOut);
        if (result != VK_SUCCESS || !fsrStarts) return result;
        generator = amd;
        if (amd != null) {
            guard.hold("the first present");
        } else {
            guard.follow(false);
        }
        return result;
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
        generationUp = noGeneration == null;
        StreamlineGenerator made = new StreamlineGenerator(active, device, generationUp);
        generator = nvidia = made;
        if (!generationUp) {
            unavailable = noGeneration;
            if (settings.enabled()) LOGGER.warn("[chimera] Frame Generation off: {}", noGeneration);
        }
        startPlugins(active, made);
        return VK_SUCCESS;
    }

    /** A plugin that failed to start on the device is gone, whatever Streamline said of the GPU before. */
    private static void startPlugins(Streamline active, StreamlineGenerator made) {
        List<String> missing = active.missingReflexFunctions();
        if (!missing.isEmpty()) {
            // Frame Generation needs Reflex, so both are off
            reflexDown = FAILED;
            fail("starting Reflex", "Streamline has no " + missing + lastError());
            return;
        }
        applyReflex();
        LOGGER.debug("[chimera] frame generation: Streamline {} runs", StreamlineLibraries.VERSION);
        if (generationUp) missing = active.missingGenerationFunctions();
        if (!missing.isEmpty()) {
            fail("starting Frame Generation", "Streamline has no " + missing + lastError());
        } else if (generationUp) {
            // known from here, so the settings offer every multiplier before a frame has generated
            made.learnMax();
            if (made.maxKnown()) ChimeraConfig.get().rememberFrameGenerationMost(made.maxGenerated() + 1);
        }
    }

    private static Streamline.Version driverRequired() {
        try {
            return streamline.driverRequired(Streamline.FRAME_GENERATION);
        } catch (RuntimeException unknown) {
            return null;
        }
    }

    /** What Streamline's refusal means for the player. */
    static String unsupportedReason(int result, Streamline.Version driver) {
        return switch (result) {
            case DRIVER_OUT_OF_DATE -> driver == null || driver.major() == 0
                    ? "Needs a newer NVIDIA driver."
                    : "Needs NVIDIA driver " + driver.major() + "." + driver.minor() + " or newer.";
            case OS_OUT_OF_DATE -> "Needs a newer Windows.";
            case HARDWARE_SCHEDULING_OFF -> "Needs Hardware-accelerated GPU Scheduling, in Windows' graphics settings.";
            case NO_SUPPORTED_ADAPTER, ADAPTER_NOT_SUPPORTED -> NEEDS_RTX_40;
            default -> "Can't run here: Streamline says " + Streamline.result(result) + ".";
        };
    }

    /** VulkanMod's vkCreateSwapchainKHR, on an idle device. */
    public static int createSwapchain(VkDevice device, VkSwapchainCreateInfoKHR createInfo, LongBuffer out) {
        if (!active()) return KHRSwapchain.vkCreateSwapchainKHR(device, createInfo, null, out);
        boolean wanted = picked() && !failed;
        int result = generator.createSwapchain(createInfo, memAddress(out), wanted);
        if (wanted && !generator.ready()) {
            fail(amd == null ? "loading the plugin" : "AMD's swapchain", amd == null ? lastError() : amd.refusal());
        }
        return result;
    }

    /** Whether the setting asks for the generator the device was made for, on a GPU it generates on. */
    private static boolean picked() {
        return active() && generator.method() == settings.method() && (generationUp || amd != null);
    }

    /** VulkanMod's vkDestroySwapchainKHR. */
    public static void destroySwapchain(VkDevice device, long swapchain) {
        if (active()) {
            generator.destroySwapchain(swapchain);
        } else {
            KHRSwapchain.vkDestroySwapchainKHR(device, swapchain, null);
        }
    }

    /** VulkanMod's vkGetSwapchainImagesKHR. */
    public static int swapchainImages(VkDevice device, long swapchain, IntBuffer count, LongBuffer images) {
        if (!active()) return KHRSwapchain.vkGetSwapchainImagesKHR(device, swapchain, count, images);
        return generator.swapchainImages(swapchain, memAddress(count),
                images == null ? NULL : memAddress(images));
    }

    /** VulkanMod's vkAcquireNextImageKHR. */
    public static int acquire(VkDevice device, long swapchain, long timeout, long semaphore, long fence,
            IntBuffer index) {
        if (!active()) return KHRSwapchain.vkAcquireNextImageKHR(device, swapchain, timeout, semaphore, fence, index);
        return generator.acquire(swapchain, timeout, semaphore, fence, memAddress(index));
    }

    /** VulkanMod's vkDeviceWaitIdle: the frames a generator still holds go out first. */
    public static int waitIdle(VkDevice device) {
        return active() ? generator.waitIdle() : VK10.vkDeviceWaitIdle(device);
    }

    /** The start of the game's frame: Reflex's wait, then the simulation. */
    public static void frameStart() {
        if (!active()) return;
        long before = System.nanoTime();
        generator.frameStart();
        sleptNanos += System.nanoTime() - before;
    }

    /** How long Reflex has held frames back for the GPU since the last call. */
    public static long takeSleptNanos() {
        long slept = sleptNanos;
        sleptNanos = 0;
        return slept;
    }

    /** The game's ticks are done and its drawing starts. */
    public static void renderStart() {
        if (nvidia != null) nvidia.renderStart();
    }

    /** Whether this frame's inputs would be used: frames may generate, and none came yet. */
    public static boolean wantsInputs() {
        return mayGenerate() && generator.wantsInputs();
    }

    /** Whether the swapchain shows generated frames and nothing keeps them from it. */
    private static boolean mayGenerate() {
        return picked() && generator.ready() && !failed && generator.blocked() == null;
    }

    /** Hands over this frame's camera and images, once, while {@code command} records the frame. */
    public static void inputs(VkCommandBuffer command, FrameInputs frameInputs) {
        if (!wantsInputs()) return;
        String refused = generator.inputs(command, frameInputs);
        if (refused != null) fail("the frame's inputs", refused);
    }

    /** Whether the interface's mask is read: AMD finds the interface by the frame before it. */
    public static boolean takesMask() {
        return nvidia != null;
    }

    /** The interface's mask for the frame whose inputs went earlier; throws when it isn't taken. */
    public static void interfaceMask(VkCommandBuffer command, FrameInputs.Image mask) {
        nvidia.interfaceMask(command, mask);
    }

    /** The frame's inputs couldn't be made: Frame Generation is off until restart. */
    public static void inputsFailed(RuntimeException failure) {
        LOGGER.debug("[chimera] frame generation: inputs failed", failure);
        fail("the frame's inputs", failure.toString());
    }

    /** Whether Frame Generation reads the world's motion, so the world should write it. */
    public static boolean usesMotion() {
        return picked() && !failed;
    }

    /** The layout a frame's end leaves the swapchain's image in, to be presented. */
    public static int presentLayout() {
        return active() ? generator.presentLayout() : KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
    }

    /** VulkanMod's vkQueuePresentKHR, with Reflex's markers around it; frames generate only with inputs. */
    public static int present(VkQueue queue, VkPresentInfoKHR presentInfo) {
        if (!active()) return KHRSwapchain.vkQueuePresentKHR(queue, presentInfo);
        int before = generator.generating();
        String refused = generator.beforePresent(mayGenerate() ? settings.generated() : 0);
        if (refused != null) {
            fail("the Frame Generation options", refused);
        } else if (before == 0 && generator.generating() > 0) {
            LOGGER.debug("[chimera] frame generation: {}x, {}", generator.generating() + 1, runs());
        }
        guard.follow(risky());
        // an image AMD's took comes back in no layout to count on
        VulkanImage taken = generator.presentLayout() == KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR ? null
                : Vulkan.getSwapChain().getColorAttachment();
        int result = generator.present(queue.address(), presentInfo.address());
        if (taken != null) taken.setCurrentLayout(VK10.VK_IMAGE_LAYOUT_UNDEFINED);
        String fault = generator.afterPresent();
        RATE.present(generator.shown(), System.nanoTime());
        if (fault != null) fail("Frame Generation", fault);
        boolean shown = result == VK_SUCCESS || result == KHRSwapchain.VK_SUBOPTIMAL_KHR;
        if (shown) presented = true;
        if (shown && generator.showsGenerated() && !generated) {
            generated = true;
            guard.prove();
            LOGGER.info("[chimera] Frame Generation on: {}x, {}", generator.shown(), runs());
        }
        guard.follow(risky());
        return result;
    }

    /** What runs beside the frames, for the log. */
    private static String runs() {
        return amd != null ? "AMD FSR" : "Reflex " + reflexMode();
    }

    private static boolean risky() {
        return risky(presented, generator.generating() > 0, generated);
    }

    /** Whether a crash now would be the vendor's: before its first present, or its first generated frame. */
    static boolean risky(boolean presented, boolean asked, boolean generated) {
        return !presented || asked && !generated;
    }

    /** Ahead of a fullscreen change: generation stops and its frames go out before the window changes. */
    public static void windowChanging() {
        if (active()) generator.stop();
    }

    /** Takes the Performance page's settings; what the device was made for changes only with the game's restart. */
    public static void configure(FrameGenerationSettings next) {
        FrameGenerationSettings previous = settings;
        ReflexMode before = reflexMode();
        settings = next;
        if (!active()) return;
        if (reflexMode() != before) applyReflex();
        // the plugin loads and unloads with a new swapchain, as AMD's comes and goes with its own
        boolean was = generator.method() == previous.method();
        boolean is = generator.method() == next.method();
        boolean version = amd != null && next.fsrVersion() != previous.fsrVersion();
        if (is != was || is && version) Renderer.scheduleSwapChainUpdate();
    }

    private static void applyReflex() {
        if (reflexDown != null || streamline == null) return;
        ReflexMode mode = reflexMode();
        int result = streamline.reflexMode(mode.value);
        if (result != Streamline.OK) {
            LOGGER.debug("[chimera] frame generation: Reflex options failed: {}", Streamline.result(result));
        } else if (!settings.enabled()) {
            LOGGER.info("[chimera] Reflex {}", mode);
        }
    }

    /** Reflex as it runs: Frame Generation holds it on only while frames can generate. */
    private static ReflexMode reflexMode() {
        return generationUp && !failed ? settings.reflexInUse() : settings.reflex();
    }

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
        return block(true);
    }

    /** Why {@code method} can't run here, for the player; null when it can, a restart away or not. */
    public static String unavailable(FrameGenerationMethod method) {
        return switch (method) {
            case OFF -> null;
            case DLSS -> unavailable();
            case FSR -> {
                if (fsrDown != null) yield fsrDown;
                String block = fsrBlock();
                yield block == null ? Fsr.queueBlock() : block;
            }
        };
    }

    /** Whether the device was made without what {@code method} needs, so that it waits for a restart. */
    public static boolean needsRestart(FrameGenerationMethod method) {
        return !active() || generator.method() != method;
    }

    /** Why AMD's FSR 4 generator can't run, for the player; null when it can or nobody has asked it. */
    public static String fsr4Unavailable() {
        return amd == null ? null : amd.fsr4Unavailable();
    }

    /** Why Streamline can't start here, for Frame Generation or for Reflex alone; null when it can. */
    private static String block(boolean generation) {
        String block = platformBlock();
        if (block != null) return block;
        DlssGpu gpu = Dlss.gpu();
        if (gpu == null || generation && !gpu.fp8()) return generation ? NEEDS_RTX_40 : NEEDS_NVIDIA;
        return StreamlineLibraries.ready(Dlss.folder()) ? null : NEEDS_LIBRARIES;
    }

    /** That the start guard turned the setting off this session, for the player; else null. */
    public static String turnedOff() {
        return turnedOff;
    }

    /** As {@link #turnedOff}, for Reflex, which AMD's start doesn't touch. */
    public static String reflexTurnedOff() {
        return reflexTurnedOff;
    }

    /** Whether Frame Generation waits only for NVIDIA's libraries. */
    public static boolean needsLibraries() {
        return NEEDS_LIBRARIES.equals(unavailable()) || NEEDS_LIBRARIES.equals(reflexUnavailable());
    }

    /** Whether AMD's waits only for its libraries. */
    public static boolean needsFsrLibraries() {
        return NEEDS_FSR_LIBRARIES.equals(unavailable(FrameGenerationMethod.FSR));
    }

    /** As {@link #unavailable}, for Reflex, which needs no RTX 40. */
    public static String reflexUnavailable() {
        if (reflexDown != null || streamline != null) return reflexDown;
        return block(false);
    }

    /** Reflex's state in a word or two, for F3, while it is on without Frame Generation. */
    public static String reflexStatus() {
        if (reflexUnavailable() != null) return "off";
        if (!streamlineRuns()) return "restart needed";
        return reflexMode() == ReflexMode.BOOST ? "boost" : "on";
    }

    /** The frames shown a second and, of those, the ones the game drew; nothing until a second is counted. */
    private static String rates() {
        return RATE.shown() == 0 ? "" : ", " + RATE.shown() + " fps (" + RATE.drawn() + ")";
    }

    /** Frame Generation's state in a few words, for F3, while the setting is on; {@code pack} for a loaded one. */
    public static String status(boolean pack) {
        if (running()) return multiplier() + "x" + rates();
        if (failed) return "failed";
        if (picked() && generator.blocked() != null) return generator.blocked();
        if (unavailable(settings.method()) != null) return "off";
        if (needsRestart(settings.method())) return "restart needed";
        return pack ? "idle" : "no shader pack";
    }

    /** The frames shown for each drawn one now; one while no frames generate. */
    public static int multiplier() {
        return active() ? generator.shown() : 1;
    }

    /** The most frames this GPU shows for each drawn one, once Streamline has said; else NVIDIA's least. */
    public static int maxMultiplier() {
        return nvidia != null ? nvidia.maxGenerated() + 1 : FrameGenerationSettings.MIN_MULTIPLIER;
    }

    /** Whether Streamline has said how many frames this GPU generates, which it does once frames generate. */
    public static boolean maxMultiplierKnown() {
        return nvidia != null && nvidia.maxKnown();
    }

    /** Whether the game presents through a generator. */
    public static boolean active() {
        return generator != null;
    }

    /** Whether Streamline made the device, for DLSS Frame Generation or for Reflex. */
    public static boolean streamlineRuns() {
        return nvidia != null;
    }

    /** Whether frames generate now. */
    public static boolean running() {
        return active() && generator.generating() > 0;
    }

    /** Frame Generation off until restart after {@code step} failed; a new swapchain unloads the plugin. */
    private static void fail(String step, String detail) {
        if (failed) return;
        failed = true;
        if (amd != null) {
            fsrDown = FAILED;
        } else {
            unavailable = FAILED;
        }
        LOGGER.warn("[chimera] Frame Generation off until restart: {} failed: {}", step, detail);
        if (!active()) return;
        // Reflex falls back to the player's own mode
        applyReflex();
        Renderer.scheduleSwapChainUpdate();
    }

    private static String lastError() {
        return StreamlineGenerator.lastError();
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
        reflexDown = FAILED;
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
        generator = null;
        nvidia = null;
        amd = null;
        if (closing == null) {
            // AMD's ended with the swapchain
            if (guard != null) guard.follow(false);
            return;
        }
        try {
            closing.close();
        } catch (RuntimeException failure) {
            LOGGER.debug("[chimera] frame generation: Streamline's shutdown failed", failure);
        }
        guard.follow(false);
    }
}
