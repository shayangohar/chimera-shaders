// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import net.chimera.config.ChimeraConfig;
import net.chimera.config.Upscaling;
import net.chimera.framegen.StartGuard;
import net.chimera.upscale.Upscale;
import net.chimera.upscale.UpscaleQuality;
import net.chimera.upscale.UpscaleSettings;
import net.chimera.upscale.Upscaler;
import net.neoforged.fml.loading.FMLPaths;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.Vulkan;
import org.lwjgl.system.Platform;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * AMD's FSR 3.1 on VulkanMod's device, which is ready for it with or without AMD's libraries, so they can be added
 * without a restart. They load the first time the player picks FSR; any failure turns FSR off until restart. FSR 4
 * needs device extensions Chimera doesn't turn on, so it is never picked.
 */
public final class Fsr {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    /** AMD frees a frame's image views three upscales later, while the GPU may still read them in a longer queue. */
    static final int MOST_QUEUED_FRAMES = 3;
    /** Smaller windows leave some of FSR's own images without a pixel. */
    private static final int MIN_OUTPUT = 32;

    private static FsrApi api;
    private static FsrApi.Version version;
    /** Turns the setting off after AMD's library took the game down as it started. */
    private static StartGuard guard;
    /** For the player, once the start guard has turned the setting off this session. */
    private static String turnedOff;
    /** Whether AMD's libraries, whole and unaltered, were in place at the last look. */
    private static boolean found;
    private static boolean running;
    /** Whether FSR failed this session, which keeps it off until restart. */
    private static boolean failed;

    private Fsr() {}

    /** Where the player's download goes, and where a copy by hand is found. */
    public static Path folder() {
        return FMLPaths.GAMEDIR.get().resolve("chimera").resolve("fsr");
    }

    /** Why FSR can't run here now, for the player, or null when it can. */
    public static String unavailable() {
        if (Platform.get() != Platform.WINDOWS) return "FSR needs Windows, the only system AMD's library is for.";
        if (!found) return "FSR needs AMD's FSR libraries.";
        if (!queueFits()) return "FSR needs VulkanMod's Render queue size at " + MOST_QUEUED_FRAMES + " or less.";
        return null;
    }

    /** Whether the player can download AMD's libraries now. */
    public static boolean downloadOffered() {
        return Platform.get() == Platform.WINDOWS && !found;
    }

    /** Takes the libraries once they're in chimera/fsr, downloaded or copied; true when they were just found. */
    public static boolean findLibrary() {
        if (found || Platform.get() != Platform.WINDOWS) return false;
        found = FsrLibraries.present(folder(), FsrLibraries.ALL);
        return found;
    }

    /** Runs FSR where the settings pick it and this machine and session allow; loads AMD's libraries once. */
    public static void follow(UpscaleSettings settings) {
        boolean was = running;
        // hashing the libraries can wait until FSR is wanted
        if (settings.method() == Upscaling.FSR) findLibrary();
        running = settings.method() == Upscaling.FSR && !failed && found && (api != null || start());
        if (running()) {
            LOGGER.info("[chimera] FSR on: {}, version {}", settings.mode(), version.name());
        } else if (was) {
            LOGGER.info("[chimera] FSR off");
        }
    }

    /** Whether FSR upscales the world. */
    public static boolean running() {
        return running && queueFits();
    }

    /** Whether FSR failed this session, which keeps it off until restart. */
    public static boolean failed() {
        return failed;
    }

    /** That the start guard turned the setting off this session, for the player; else null. */
    public static String turnedOff() {
        return turnedOff;
    }

    /** How FSR upscales a {@code width} x {@code height} window, or null when it doesn't. */
    public static Upscale upscale(int width, int height) {
        if (!running() || width < MIN_OUTPUT || height < MIN_OUTPUT) return null;
        UpscaleQuality quality = Upscaler.settings().mode().quality(width, height);
        return new Upscale(Upscaling.FSR, quality, renderSize(width, quality), renderSize(height, quality));
    }

    /** AMD's render size for one side of the window, cut to a whole pixel as AMD's own query does. */
    static int renderSize(int display, UpscaleQuality quality) {
        return (int) (display / switch (quality) {
            case DLAA -> 1.0F;
            case QUALITY -> 1.5F;
            case BALANCED -> 1.7F;
            case PERFORMANCE -> 2.0F;
            case ULTRA_PERFORMANCE -> 3.0F;
        });
    }

    /** The FSR version that runs, such as 3.1.6. */
    public static String variant() {
        return version.name();
    }

    /** Whether FSR can be told of a colour image in {@code format}. */
    public static boolean reads(int format) {
        return FsrStruct.format(format) != 0;
    }

    /** An FSR upscaler for {@code upscale}; its alpha comes out as 1. */
    public static FsrContext create(Upscale upscale, int windowWidth, int windowHeight, boolean hdr) {
        if (api == null) throw new IllegalStateException("FSR is not loaded");
        guard.follow(true);
        try {
            return FsrContext.create(api, version, upscale.width(), upscale.height(), windowWidth, windowHeight, hdr);
        } finally {
            guard.follow(false);
        }
    }

    /** Turns FSR off until restart after {@code step} failed; a swapchain update rebuilds the pack at full size. */
    public static void fail(String step, RuntimeException failure) {
        if (!running) return;
        running = false;
        failed = true;
        LOGGER.warn("[chimera] FSR off until restart: {} failed: {}", step, failure.toString());
        LOGGER.debug("[chimera] fsr: failure", failure);
        Renderer.scheduleSwapChainUpdate();
    }

    /** Ends FSR at VulkanMod's teardown. */
    public static void shutdown() {
        running = false;
        api = null;
    }

    /** Loads AMD's libraries; false, with FSR off, when they don't load, hold no FSR 3 or crashed the last start. */
    private static boolean start() {
        guard = new StartGuard(folder().resolve("fsr.starting"));
        if (!guard.begin()) {
            // the player may pick it again; that start then has no mark against it
            ChimeraConfig.get().setUpscaling(Upscaling.OFF);
            turnedOff = "Turned off: the game closed unexpectedly while FSR started.";
            LOGGER.warn("[chimera] FSR turned off: the game closed while it started");
            return false;
        }
        turnedOff = null;
        try {
            FsrApi loaded = FsrApi.load(folder(), FsrLibraries.ALL, Vulkan.getVkDevice());
            List<FsrApi.Version> versions = loaded.versions();
            LOGGER.debug("[chimera] fsr: versions {}", versions);
            version = choose(versions);
            if (version == null) throw new IllegalStateException("no FSR 3 among " + versions);
            api = loaded;
            return true;
        } catch (IOException | RuntimeException failure) {
            LOGGER.warn("[chimera] FSR off: {}", failure.toString());
            LOGGER.debug("[chimera] fsr: failure", failure);
            failed = true;
            return false;
        } finally {
            guard.follow(false);
        }
    }

    /** The newest FSR 3 of {@code versions}, newest first, that the library itself holds, or null. */
    static FsrApi.Version choose(List<FsrApi.Version> versions) {
        return versions.stream().filter(version -> version.name().startsWith("3.") && !version.name().endsWith("*"))
                .findFirst().orElse(null);
    }

    private static boolean queueFits() {
        return Renderer.getFramesNum() <= MOST_QUEUED_FRAMES;
    }
}
