// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import net.chimera.ChimeraMod;
import net.chimera.config.ChimeraConfig;
import net.chimera.config.Upscaling;
import net.chimera.framegen.FrameGeneration;
import net.chimera.render.ChimeraDevice;
import net.chimera.upscale.Upscale;
import net.chimera.upscale.UpscaleQuality;
import net.chimera.upscale.UpscaleSettings;
import net.chimera.upscale.Upscaler;
import net.neoforged.fml.loading.FMLPaths;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.Vulkan;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.Platform;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkExtensionProperties;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

import static org.lwjgl.vulkan.VK10.vkEnumerateInstanceExtensionProperties;

/**
 * DLSS on VulkanMod's device. An RTX card's device is always made with what NGX wants, so that DLSS, and a library
 * added later, run without a restart. NGX itself loads the first time DLSS is to run, and never for anyone else; any
 * failure of it turns DLSS off until restart.
 */
public final class Dlss {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    /** DLSS refuses smaller outputs (NVIDIA's guide, 3.3.1). */
    static final int MIN_OUTPUT = 32;
    /** NVSDK_NGX_Feature_Support_Result bits. */
    static final int DRIVER_UNSUPPORTED = 2;
    static final int ADAPTER_UNSUPPORTED = 4;
    static final int OS_UNSUPPORTED = 8;
    private static final String NEEDS_RTX = "DLSS needs an NVIDIA RTX graphics card.";
    private static final String NEEDS_DRIVER = "DLSS needs a newer NVIDIA driver.";
    private static final String NEEDS_RESTART = "DLSS takes effect after a restart.";

    /** The extensions the instance and the device were made with. */
    private static final Set<String> ENABLED = new HashSet<>();

    private static NgxCore core;
    /** For the player; null while DLSS can run. */
    private static String unavailable = "Vulkan is not up yet";
    private static boolean extensionsOn;
    private static boolean needsLibrary;
    private static Ngx ngx;
    private static DlssGpu gpu;
    private static boolean running;
    /** Whether NGX or DLSS failed this session, which keeps DLSS off until restart. */
    private static boolean failed;

    private Dlss() {}

    /** What NGX wants of the instance, as far as the loader offers it; none where DLSS can't run on any card. */
    public static List<String> instanceExtensions() {
        if (Ngx.renderDocLayer()) return off("DLSS can't run while RenderDoc's Vulkan layer is on.", null);
        if (Platform.get() == Platform.MACOSX) return off(NEEDS_RTX, "NGX is for Windows and Linux");
        unavailable = null;
        return NgxExtensions.toEnable(NgxExtensions.INSTANCE, ChimeraConfig.get().dlssExtensions(),
                offeredInstanceExtensions()::contains);
    }

    /** What NGX wants of {@code physical}'s device, library or not, as far as it offers it; only on an RTX card. */
    public static List<String> deviceExtensions(VkPhysicalDevice physical) {
        gpu = DlssGpu.of(physical);
        if (unavailable != null) return List.of();
        if (!gpu.rtx()) return off(NEEDS_RTX, "the game runs on " + gpu.name());
        needsLibrary = !hasLibrary(folder());
        if (needsLibrary) {
            unavailable = missingLibrary(folder());
            makeFolder();
        }
        extensionsOn = true;
        List<String> wanted = NgxExtensions.toEnable(NgxExtensions.DEVICE, ChimeraConfig.get().dlssExtensions(),
                name -> ChimeraDevice.supportsExtension(physical, name));
        LOGGER.debug("[chimera] dlss: device extensions {} on {}{}", wanted, gpu, needsLibrary ? ", no library" : "");
        return wanted;
    }

    /** The instance or the device is made with {@code names}, NGX's and all others. */
    public static void madeWith(Collection<String> names) {
        ENABLED.addAll(names);
    }

    /** What NGX's support bits mean for the player; null when none rules DLSS out. */
    static String unsupportedReason(int bits) {
        if ((bits & ADAPTER_UNSUPPORTED) != 0) return NEEDS_RTX;
        if ((bits & DRIVER_UNSUPPORTED) != 0) return NEEDS_DRIVER;
        if ((bits & OS_UNSUPPORTED) != 0) return "DLSS needs a newer version of Windows.";
        return null;
    }

    /** Whether the device is made for NGX, which reads buffers by device address. */
    public static boolean deviceReady() {
        return extensionsOn;
    }

    /** Whether DLSS waits only for NVIDIA's library. */
    public static boolean needsLibrary() {
        return needsLibrary;
    }

    /** Takes the library once it's in chimera/dlss, downloaded or copied; true when it was just found. */
    public static boolean findLibrary() {
        if (!needsLibrary || !hasLibrary(folder())) return false;
        needsLibrary = false;
        unavailable = null;
        return true;
    }

    /** Where NGX writes and finds NVIDIA's library. */
    public static Path folder() {
        return FMLPaths.GAMEDIR.get().resolve("chimera").resolve("dlss");
    }

    /** For a player who copies the library by hand. */
    private static void makeFolder() {
        try {
            Files.createDirectories(folder());
        } catch (IOException readOnly) {
            LOGGER.debug("[chimera] dlss: no folder for the library: {}", readOnly.toString());
        }
    }

    /** Why DLSS waits, for the player; Windows offers a download instead of the folder. */
    static String missingLibrary(Path folder) {
        return Platform.get() == Platform.WINDOWS ? "DLSS needs NVIDIA's DLSS library."
                : "DLSS needs NVIDIA's libnvidia-ngx-dlss.so in " + folder + ".";
    }

    /** How DLSS upscales a {@code width} x {@code height} window, or null when it doesn't. */
    public static Upscale upscale(int width, int height) {
        if (!running || width < MIN_OUTPUT || height < MIN_OUTPUT) return null;
        UpscaleQuality quality = Upscaler.settings().mode().quality(width, height);
        try {
            Ngx.RenderSize size = ngx.renderSize(width, height, quality);
            if (size.width() <= 0 || size.height() <= 0 || size.width() > width || size.height() > height) {
                throw new IllegalStateException("render size " + size + " for " + width + "x" + height);
            }
            return new Upscale(Upscaling.DLSS, quality, size.width(), size.height());
        } catch (RuntimeException failure) {
            fail("the render size query", failure);
            return null;
        }
    }

    /** The model DLSS upscales with, or empty where NVIDIA picks it. */
    public static String variant() {
        Ngx.Preset model = model(Upscaler.settings().model(), gpu);
        return model == Ngx.Preset.AUTO ? "" : "preset " + model;
    }

    /** The preset NGX is asked for: the player's, or for Auto the one that suits {@code gpu}. */
    static Ngx.Preset model(Ngx.Preset chosen, DlssGpu gpu) {
        return chosen != Ngx.Preset.AUTO || gpu == null ? chosen : gpu.autoModel();
    }

    /**
     * A DLSS instance for {@code upscale}, created on VulkanMod's immediate command buffer, which this waits on. HDR
     * colour takes DLSS's own exposure, and {@code alpha} is upscaled too where the pack may still read it.
     */
    public static DlssFeature create(Upscale upscale, int displayWidth, int displayHeight, boolean hdr,
            boolean alpha) {
        if (ngx == null) throw new IllegalStateException("NGX is not up");
        int flags = DlssFeature.DISPLAY_READY | (alpha ? DlssFeature.FLAG_ALPHA_UPSCALING : 0)
                | (hdr ? DlssFeature.FLAG_HDR | DlssFeature.FLAG_AUTO_EXPOSURE : 0);
        VkCommandBuffer command = Vulkan.beginImmediateCmd();
        try {
            return DlssFeature.create(ngx, command, upscale.width(), upscale.height(), displayWidth, displayHeight,
                    upscale.quality(), model(Upscaler.settings().model(), gpu), flags);
        } finally {
            Vulkan.endImmediateCmd();
        }
    }

    /** Turns DLSS off until restart after {@code step} failed; a swapchain update rebuilds the pack at full size. */
    public static void fail(String step, RuntimeException failure) {
        if (!running) return;
        running = false;
        failed = true;
        LOGGER.warn("[chimera] DLSS off until restart: {} failed: {}", step, failure.toString());
        LOGGER.debug("[chimera] dlss: failure", failure);
        Renderer.scheduleSwapChainUpdate();
    }

    /** Whether DLSS upscales the world. */
    public static boolean running() {
        return running;
    }

    /** Why DLSS can't run on this machine, for the player, or null when it can. */
    public static String unavailable() {
        return unavailable;
    }

    /** Whether DLSS failed this session, which keeps it off until restart. */
    public static boolean failed() {
        return failed;
    }

    /** The card the game runs on, whoever made it; null before the device is chosen. */
    public static DlssGpu gpu() {
        return gpu;
    }

    /** Shuts NGX down at VulkanMod's teardown, once every DLSS instance is released. */
    public static void shutdown() {
        running = false;
        if (ngx != null) ngx.close();
        ngx = null;
    }

    /** Runs DLSS where the settings pick it and this machine and session allow; starts NGX once. */
    public static void follow(UpscaleSettings settings) {
        boolean was = running;
        running = settings.method() == Upscaling.DLSS && !failed && unavailable == null && (ngx != null || startNgx());
        if (running) {
            LOGGER.info("[chimera] DLSS on: {}, model {}", settings.mode(), settings.model());
        } else if (was) {
            LOGGER.info("[chimera] DLSS off");
        }
    }

    /** Loads and starts NGX; false, with NGX shut down, when it rules DLSS out here, or fails, until restart. */
    private static boolean startNgx() {
        try {
            if (core == null) core = NgxCore.load();
        } catch (RuntimeException failure) {
            return ruledOut(NEEDS_DRIVER, "no NGX core: " + failure);
        }
        Path folder = folder();
        Ngx.Setup setup = new Ngx.Setup(ChimeraMod.version(), folder, List.of(folder));
        // NGX isn't thread safe, and Streamline's may be generating frames on a thread of its own
        boolean shared = FrameGeneration.streamlineRuns();
        try {
            ngx = Ngx.init(core, Vulkan.getVkDevice(), setup, shared);
            String against = ngx.owned() ? against(setup) : null;
            if (against != null) return ruledOut(against, "NGX " + core.path + " on " + gpu);
            Ngx.Support support = ngx.support();
            if (!support.available()) throw new IllegalStateException("NGX reports DLSS unavailable: " + support);
            return true;
        } catch (RuntimeException failure) {
            shutdown();
            String unsupported = shared ? null
                    : unsupportedReason(Ngx.unsupported(core, Vulkan.getVkDevice().getPhysicalDevice(), setup));
            if (unsupported != null) return ruledOut(unsupported, failure.toString());
            LOGGER.warn("[chimera] DLSS off: NGX failed: {}", failure.toString());
            LOGGER.debug("[chimera] dlss: NGX failure", failure);
            failed = true;
            return false;
        }
    }

    /** False, with DLSS off for {@code reason} and not for a failure, which a restart might mend. */
    private static boolean ruledOut(String reason, String detail) {
        shutdown();
        off(reason, detail);
        LOGGER.warn("[chimera] DLSS off: {} ({})", reason, detail);
        return false;
    }

    /** What NGX, now that it runs and answers at once, has against DLSS here, for the player; null for nothing. */
    private static String against(Ngx.Setup setup) {
        VkPhysicalDevice physical = Vulkan.getVkDevice().getPhysicalDevice();
        String unsupported = unsupportedReason(Ngx.unsupported(core, physical, setup));
        if (unsupported != null) return unsupported;
        List<String> lacking = lacking(physical, setup);
        Set<String> instances = offeredInstanceExtensions();
        return switch (NgxExtensions.gap(lacking,
                name -> instances.contains(name) || ChimeraDevice.supportsExtension(physical, name))) {
            case NONE -> null;
            case DRIVER -> NEEDS_DRIVER;
            case UNTIL_RESTART -> {
                LOGGER.info("[chimera] DLSS wants {} as well, which the next launch asks for", lacking);
                ChimeraConfig.get().rememberDlssExtensions(lacking);
                yield NEEDS_RESTART;
            }
        };
    }

    /** What NGX wants that the game was made without; none where it can't say, as its support has the last word. */
    private static List<String> lacking(VkPhysicalDevice physical, Ngx.Setup setup) {
        try {
            List<String> asked = new ArrayList<>(Ngx.instanceExtensions(core, setup));
            asked.addAll(Ngx.deviceExtensions(core, physical, setup));
            LOGGER.debug("[chimera] dlss: NGX core {} wants {}", core.path, asked);
            return NgxExtensions.lacking(asked, ENABLED);
        } catch (RuntimeException unanswered) {
            LOGGER.debug("[chimera] dlss: NGX core {} doesn't say what it wants: {}", core.path,
                    unanswered.toString());
            return List.of();
        }
    }

    static boolean hasLibrary(Path folder) {
        String prefix = Platform.get() == Platform.LINUX ? "libnvidia-ngx-dlss.so" : DlssDownload.FILE;
        try (Stream<Path> files = Files.list(folder)) {
            return files.anyMatch(file -> file.getFileName().toString().toLowerCase(Locale.ROOT).startsWith(prefix));
        } catch (IOException unreadable) {
            return false;
        }
    }

    /** DLSS off for this machine: {@code reason} for the player, {@code detail} for the log. */
    private static List<String> off(String reason, String detail) {
        unavailable = reason;
        LOGGER.debug("[chimera] dlss: unavailable: {}{}", reason, detail == null ? "" : " (" + detail + ")");
        return List.of();
    }

    private static Set<String> offeredInstanceExtensions() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer count = stack.mallocInt(1);
            vkEnumerateInstanceExtensionProperties((String) null, count, null);
            VkExtensionProperties.Buffer properties = VkExtensionProperties.malloc(count.get(0), stack);
            vkEnumerateInstanceExtensionProperties((String) null, count, properties);
            Set<String> names = new HashSet<>();
            for (VkExtensionProperties extension : properties) names.add(extension.extensionNameString());
            return names;
        }
    }
}
