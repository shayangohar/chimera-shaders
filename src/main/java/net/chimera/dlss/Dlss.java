// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import net.chimera.ChimeraMod;
import net.chimera.config.ChimeraConfig;
import net.chimera.config.ObjectMotion;
import net.chimera.render.ChimeraDevice;
import net.neoforged.fml.loading.FMLPaths;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.Vulkan;
import net.vulkanmod.vulkan.device.DeviceManager;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.Platform;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkExtensionProperties;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

import static org.lwjgl.vulkan.VK10.vkEnumerateInstanceExtensionProperties;
import static org.lwjgl.vulkan.VK10.vkGetPhysicalDeviceProperties;

/**
 * DLSS on VulkanMod's device. NGX's extensions go on whenever the NGX core is found on an NVIDIA GPU, so a DLSS
 * library downloaded into chimera/dlss later runs without a restart; with the library, NGX must also say the GPU
 * can run DLSS. NGX itself starts the first time the player picks DLSS. Any NGX failure turns DLSS off until
 * restart.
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

    /** The pack's render size at {@code quality}. */
    public record Upscale(Ngx.Quality quality, int width, int height) {}

    private static NgxCore core;
    private static Ngx.Setup setup;
    /** For the player; null while DLSS can run. */
    private static String unavailable = "Vulkan is not up yet";
    private static boolean started;
    /** Whether NGX's device extensions went on. */
    private static boolean extensionsOn;
    /** Whether DLSS waits only for NVIDIA's library in chimera/dlss. */
    private static boolean needsLibrary;
    private static Ngx ngx;
    private static DlssGpu gpu;
    /** The player's settings; read from chimera.properties when DLSS first starts. */
    private static DlssSettings settings;
    private static boolean running;
    /** Whether NGX or DLSS failed this session, which keeps DLSS off until restart. */
    private static boolean failed;

    private Dlss() {}

    /** NGX's instance extensions the loader offers; none without the NGX core. */
    public static List<String> instanceExtensions() {
        if (Ngx.renderDocLayer()) return off("DLSS can't run while RenderDoc's Vulkan layer is on.", null);
        try {
            Path folder = Files.createDirectories(folder());
            setup = new Ngx.Setup(ChimeraMod.version(), folder, List.of(folder));
            core = NgxCore.load();
            List<String> asked = Ngx.instanceExtensions(core, setup);
            Set<String> offered = offeredInstanceExtensions();
            LOGGER.debug("[chimera] dlss: NGX core {}, instance extensions {}", core.path, asked);
            if (!offered.containsAll(asked)) {
                return off("DLSS needs a newer graphics driver.", "the Vulkan loader lacks " + asked);
            }
            unavailable = "NGX's device extensions are not on";
            return asked;
        } catch (RuntimeException | IOException failure) {
            return off(NEEDS_RTX, "no NGX core: " + failure);
        }
    }

    /**
     * NGX's device extensions for {@code physical}, with or without the library; none once NGX is missing or says
     * the GPU can't run DLSS.
     */
    public static List<String> deviceExtensions(VkPhysicalDevice physical) {
        if (core == null) return List.of();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceProperties properties = VkPhysicalDeviceProperties.malloc(stack);
            vkGetPhysicalDeviceProperties(physical, properties);
            gpu = DlssGpu.of(properties.deviceNameString(), properties.vendorID(), properties.deviceID());
            if (properties.vendorID() != DlssGpu.NVIDIA) return off(NEEDS_RTX, "the game runs on " + gpu.name());
            // without the library NGX can't say whether the GPU runs DLSS; findLibrary asks
            boolean library = hasLibrary(setup.dataFolder());
            String unsupported = library ? unsupportedReason(Ngx.unsupported(core, physical, setup)) : null;
            if (unsupported != null) return off(unsupported, "NGX's feature requirements on " + gpu.name());
            List<String> asked = Ngx.deviceExtensions(core, physical, setup);
            LOGGER.debug("[chimera] dlss: device extensions {} on {}{}", asked, gpu, library ? "" : ", no library");
            for (String name : asked) {
                if (!ChimeraDevice.supportsExtension(physical, name)) {
                    return off("DLSS needs a newer graphics driver.", "the device lacks " + name);
                }
            }
            extensionsOn = true;
            needsLibrary = !library;
            unavailable = library ? null : missingLibrary(setup.dataFolder());
            return asked;
        } catch (RuntimeException failure) {
            return off("DLSS can't start: " + failure.getMessage(), failure.toString());
        }
    }

    /** What NGX's support bits mean for the player; null when none rules DLSS out. */
    static String unsupportedReason(int bits) {
        if ((bits & ADAPTER_UNSUPPORTED) != 0) return NEEDS_RTX;
        if ((bits & DRIVER_UNSUPPORTED) != 0) return "DLSS needs a newer NVIDIA driver.";
        if ((bits & OS_UNSUPPORTED) != 0) return "DLSS needs a newer version of Windows.";
        return null;
    }

    /** Whether NGX's device extensions went on, with which DLSS reads buffers by device address. */
    public static boolean deviceReady() {
        return extensionsOn;
    }

    /** Whether DLSS waits only for NVIDIA's library. */
    public static boolean needsLibrary() {
        return needsLibrary;
    }

    /**
     * Takes the library once it's in chimera/dlss, downloaded or copied there; NGX's requirements then say whether
     * this GPU runs DLSS.
     */
    public static void findLibrary() {
        if (!needsLibrary || !hasLibrary(setup.dataFolder())) return;
        needsLibrary = false;
        unavailable = unsupportedReason(Ngx.unsupported(core, DeviceManager.physicalDevice, setup));
        if (unavailable != null) LOGGER.info("[chimera] DLSS off: {}", unavailable);
        if (!started) return;
        boolean was = running;
        follow();
        if (running != was) Renderer.scheduleSwapChainUpdate();
    }

    /** Where NGX writes and finds NVIDIA's library. */
    public static Path folder() {
        return FMLPaths.GAMEDIR.get().resolve("chimera").resolve("dlss");
    }

    /** For the player: Windows downloads the library from the Performance page; elsewhere they put it in place. */
    static String missingLibrary(Path folder) {
        return Platform.get() == Platform.WINDOWS ? "DLSS needs NVIDIA's DLSS library."
                : "DLSS needs NVIDIA's libnvidia-ngx-dlss.so in " + folder + ".";
    }

    /** How DLSS upscales a {@code width} x {@code height} window, or null when it doesn't; starts NGX once. */
    public static Upscale upscale(int width, int height) {
        if (!started) start();
        if (!running || width < MIN_OUTPUT || height < MIN_OUTPUT) return null;
        Ngx.Quality quality = settings.mode().quality(width, height);
        try {
            Ngx.RenderSize size = ngx.renderSize(width, height, quality);
            if (size.width() <= 0 || size.height() <= 0 || size.width() > width || size.height() > height) {
                throw new IllegalStateException("render size " + size + " for " + width + "x" + height);
            }
            return new Upscale(quality, size.width(), size.height());
        } catch (RuntimeException failure) {
            fail("the render size query", failure);
            return null;
        }
    }

    /** The model DLSS upscales with now. */
    public static Ngx.Preset model() {
        return settings == null ? Ngx.Preset.AUTO : model(settings.model(), gpu);
    }

    /** The preset NGX is asked for: the player's, or for Auto the one that suits {@code gpu}. */
    static Ngx.Preset model(Ngx.Preset chosen, DlssGpu gpu) {
        return chosen != Ngx.Preset.AUTO || gpu == null ? chosen : gpu.autoModel();
    }

    /** Whether DLSS still runs this session; starts NGX once. */
    public static boolean on() {
        if (!started) start();
        return running;
    }

    /** A DLSS instance for {@code upscale}, created on VulkanMod's immediate command buffer, which this waits on. */
    public static DlssFeature createFeature(Upscale upscale, Ngx.Preset model, int displayWidth, int displayHeight,
                                            int flags) {
        if (ngx == null) throw new IllegalStateException("NGX is not up");
        VkCommandBuffer command = Vulkan.beginImmediateCmd();
        try {
            return DlssFeature.create(ngx, command, upscale.width(), upscale.height(), displayWidth, displayHeight,
                    upscale.quality(), model, flags);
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

    /** Takes the Performance page's settings; a change to what DLSS runs on rebuilds the targets. */
    public static void configure(DlssSettings next) {
        DlssSettings previous = settings;
        settings = next;
        if (!started || !next.rebuildsFrom(previous)) return;
        follow();
        Renderer.scheduleSwapChainUpdate();
    }

    /** The sharpening after DLSS, from 0 to 1; none while DLSS doesn't run. */
    public static float sharpness() {
        return running ? settings.sharpness() / 100.0F : 0.0F;
    }

    /** What a pack loaded now writes its own motion for; nothing while DLSS doesn't run. */
    public static ObjectMotion objectMotion() {
        return on() ? settings.objectMotion() : ObjectMotion.OFF;
    }

    /** Whether the pack's passes after its TAA run at window size, after DLSS. */
    public static boolean postAtWindowSize() {
        return on() && settings.fullResPost();
    }

    /** Whether a pack loaded now takes DLSS's changes to its TAA settings. */
    public static boolean changesPackTaa() {
        return on() && settings.packTaa();
    }

    /** The player's offset to NVIDIA's mip bias, in levels. */
    public static float mipBiasOffset() {
        return settings == null ? 0.0F : settings.mipBias() / 4.0F;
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

    /** Null before the device is chosen, or without NGX. */
    public static DlssGpu gpu() {
        return gpu;
    }

    /** Shuts NGX down at VulkanMod's teardown, once every DLSS instance is released. */
    public static void shutdown() {
        running = false;
        if (ngx != null) ngx.close();
        ngx = null;
    }

    /** Reads the saved settings and follows them, or says why DLSS stays off. */
    private static void start() {
        started = true;
        if (settings == null) settings = ChimeraConfig.get().dlss();
        if (settings.enabled() && unavailable != null) {
            LOGGER.warn("[chimera] DLSS off: {}", unavailable);
        }
        follow();
    }

    /** Runs DLSS as the settings say, where this machine and session allow; starts NGX once. */
    private static void follow() {
        boolean was = running;
        running = settings.enabled() && !failed && unavailable == null && (ngx != null || startNgx());
        if (running) {
            LOGGER.info("[chimera] DLSS on: {}, model {}", settings.mode(), settings.model());
        } else if (was) {
            LOGGER.info("[chimera] DLSS off");
        }
    }

    /** Starts NGX; false, with NGX shut down and DLSS off until restart, when it fails. */
    private static boolean startNgx() {
        try {
            ngx = Ngx.init(core, Vulkan.getVkDevice(), setup);
            Ngx.Support support = ngx.support();
            if (!support.available()) throw new IllegalStateException("NGX reports DLSS unavailable: " + support);
            return true;
        } catch (RuntimeException failure) {
            LOGGER.warn("[chimera] DLSS off: NGX failed: {}", failure.toString());
            LOGGER.debug("[chimera] dlss: NGX failure", failure);
            shutdown();
            failed = true;
            return false;
        }
    }

    static boolean hasLibrary(Path folder) {
        String prefix = Platform.get() == Platform.LINUX ? "libnvidia-ngx-dlss.so" : "nvngx_dlss.dll";
        try (Stream<Path> files = Files.list(folder)) {
            return files.anyMatch(file -> file.getFileName().toString().toLowerCase(Locale.ROOT).startsWith(prefix));
        } catch (IOException unreadable) {
            return false;
        }
    }

    /** DLSS off for this machine: {@code reason} for the player, {@code detail} for the log. */
    private static List<String> off(String reason, String detail) {
        unavailable = reason;
        core = null;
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
