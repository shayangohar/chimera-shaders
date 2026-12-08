// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import net.chimera.ChimeraMod;
import net.chimera.config.ChimeraConfig;
import net.chimera.render.ChimeraDevice;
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
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

import static org.lwjgl.vulkan.VK10.vkEnumerateInstanceExtensionProperties;

/**
 * DLSS on VulkanMod's device. NGX's extensions go on whenever the NGX core and the DLSS library in chimera/dlss
 * are found; NGX itself starts the first time the player's settings turn DLSS on. Any NGX failure turns DLSS off
 * until restart.
 */
public final class Dlss {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    /** DLSS refuses smaller outputs (NVIDIA's guide, 3.3.1). */
    static final int MIN_OUTPUT = 32;

    /** The pack's render size at {@code quality}, and the model DLSS upscales it with. */
    public record Upscale(Ngx.Quality quality, int width, int height, Ngx.Preset model) {}

    private static NgxCore core;
    private static Ngx.Setup setup;
    /** Why NGX can't start, or null while it can. */
    private static String unavailable = "Vulkan is not up yet";
    private static boolean started;
    private static Ngx ngx;
    /** The player's settings; read from chimera.properties when DLSS first starts. */
    private static DlssSettings settings;
    /** The mode while DLSS runs; null when it doesn't. */
    private static Ngx.Quality quality;
    private static Ngx.Preset model = Ngx.Preset.AUTO;
    /** Whether NGX or DLSS failed this session, which keeps DLSS off until restart. */
    private static boolean failed;

    private Dlss() {}

    /** NGX's instance extensions the loader offers; none without the NGX core and the DLSS library. */
    public static List<String> instanceExtensions() {
        if (Ngx.renderDocLayer()) return off("RenderDoc's Vulkan layer is on, and NGX fails under it");
        try {
            Path folder = Files.createDirectories(FMLPaths.GAMEDIR.get().resolve("chimera").resolve("dlss"));
            if (!hasLibrary(folder)) return off("no DLSS library in " + folder);
            setup = new Ngx.Setup(ChimeraMod.version(), folder, List.of(folder));
            core = NgxCore.load();
            List<String> asked = Ngx.instanceExtensions(core, setup);
            Set<String> offered = offeredInstanceExtensions();
            LOGGER.debug("[chimera] dlss: NGX core {}, instance extensions {}", core.path, asked);
            if (!offered.containsAll(asked)) return off("the Vulkan loader lacks NGX's instance extensions " + asked);
            unavailable = "NGX's device extensions are not on";
            return asked;
        } catch (RuntimeException | IOException failure) {
            return off("no NGX: " + failure);
        }
    }

    /** NGX's device extensions for {@code physical}; none once NGX is missing or the device lacks one. */
    public static List<String> deviceExtensions(VkPhysicalDevice physical) {
        if (core == null) return List.of();
        try {
            List<String> asked = Ngx.deviceExtensions(core, physical, setup);
            LOGGER.debug("[chimera] dlss: device extensions {}", asked);
            for (String name : asked) {
                if (!ChimeraDevice.supportsExtension(physical, name)) return off("the device lacks " + name);
            }
            unavailable = null;
            return asked;
        } catch (RuntimeException failure) {
            return off("no NGX device extensions: " + failure);
        }
    }

    /** Whether NGX's device extensions went on, with which DLSS reads buffers by device address. */
    public static boolean deviceReady() {
        return core != null && unavailable == null;
    }

    /** How DLSS upscales a {@code width} x {@code height} window, or null when it doesn't; starts NGX once. */
    public static Upscale upscale(int width, int height) {
        if (!started) start();
        if (quality == null || width < MIN_OUTPUT || height < MIN_OUTPUT) return null;
        try {
            Ngx.RenderSize size = ngx.renderSize(width, height, quality);
            if (size.width() <= 0 || size.height() <= 0 || size.width() > width || size.height() > height) {
                throw new IllegalStateException("render size " + size + " for " + width + "x" + height);
            }
            return new Upscale(quality, size.width(), size.height(), model);
        } catch (RuntimeException failure) {
            fail("the render size query", failure);
            return null;
        }
    }

    /** Whether DLSS still runs this session; starts NGX once. */
    public static boolean on() {
        if (!started) start();
        return quality != null;
    }

    /** A DLSS instance for {@code upscale}, created on VulkanMod's immediate command buffer, which this waits on. */
    public static DlssFeature createFeature(Upscale upscale, int displayWidth, int displayHeight) {
        if (ngx == null) throw new IllegalStateException("NGX is not up");
        VkCommandBuffer command = Vulkan.beginImmediateCmd();
        try {
            return DlssFeature.create(ngx, command, upscale.width(), upscale.height(), displayWidth, displayHeight,
                    upscale.quality(), upscale.model(), DlssUpscale.FEATURE_FLAGS);
        } finally {
            Vulkan.endImmediateCmd();
        }
    }

    /** Turns DLSS off until restart after {@code step} failed; a swapchain update rebuilds the pack at full size. */
    public static void fail(String step, RuntimeException failure) {
        if (quality == null) return;
        quality = null;
        failed = true;
        LOGGER.warn("[chimera] dlss: {} failed, DLSS is off until restart: {}", step, failure.toString());
        LOGGER.debug("[chimera] dlss: failure", failure);
        Renderer.scheduleSwapChainUpdate();
    }

    /**
     * Takes the player's settings from the DLSS page. Once DLSS runs, a change rebuilds the targets at the new
     * render size and DLSS's instance with the new model; turning DLSS on or off loads the pack again.
     */
    public static void configure(DlssSettings next) {
        DlssSettings previous = settings;
        settings = next;
        if (!started || next.equals(previous)) return;
        follow();
        Renderer.scheduleSwapChainUpdate();
    }

    /** The mode while DLSS runs; null when it doesn't. */
    public static Ngx.Quality quality() {
        return quality;
    }

    /** Why DLSS can't run on this machine, or null when it can. */
    public static String unavailable() {
        return unavailable;
    }

    /** Whether DLSS failed this session, which keeps it off until restart. */
    public static boolean failed() {
        return failed;
    }

    /** Shuts NGX down at VulkanMod's teardown, once every DLSS instance is released. */
    public static void shutdown() {
        quality = null;
        if (ngx != null) ngx.close();
        ngx = null;
    }

    /** Reads the saved settings and follows them, or says why DLSS stays off. */
    private static void start() {
        started = true;
        if (settings == null) settings = ChimeraConfig.get().dlss();
        if (settings.enabled() && unavailable != null) {
            LOGGER.warn("[chimera] dlss: on in the settings, but {}", unavailable);
        }
        follow();
    }

    /** Runs DLSS as the settings say, as far as this machine and session allow; NGX starts the first time. */
    private static void follow() {
        Ngx.Quality wasQuality = quality;
        Ngx.Preset wasModel = model;
        if (!settings.enabled() || failed || unavailable != null) {
            quality = null;
        } else if (ngx != null || startNgx(settings.mode())) {
            quality = settings.mode();
            model = settings.model();
        }
        if (quality == wasQuality && (quality == null || model == wasModel)) return;
        LOGGER.info("[chimera] DLSS {}", quality == null ? "off"
                : model == Ngx.Preset.AUTO ? quality : quality + ", preset " + model);
    }

    /** Starts NGX for {@code mode}; false, with NGX shut down and DLSS off until restart, when it fails. */
    private static boolean startNgx(Ngx.Quality mode) {
        try {
            ngx = Ngx.init(core, Vulkan.getVkDevice(), setup);
            Ngx.Support support = ngx.support();
            if (!support.available()) throw new IllegalStateException("NGX reports DLSS unavailable: " + support);
            return true;
        } catch (RuntimeException failure) {
            LOGGER.warn("[chimera] dlss: {} asked, but NGX failed: {}", mode, failure.toString());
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

    private static List<String> off(String reason) {
        unavailable = reason;
        core = null;
        LOGGER.debug("[chimera] dlss: unavailable, {}", reason);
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
