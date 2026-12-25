// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.upscale;

import net.chimera.config.ChimeraConfig;
import net.chimera.config.ObjectMotion;
import net.chimera.config.Upscaling;
import net.chimera.dlss.Dlss;
import net.chimera.framegen.FrameGeneration;
import net.vulkanmod.vulkan.Renderer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The player's upscaling method, as the render code asks for it. The classes named for DLSS outside net.chimera.dlss
 * serve every method.
 */
public final class Upscaler {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    /** Null until the render code first asks. */
    private static UpscaleSettings settings;

    private Upscaler() {}

    /** Whether the player's method still runs this session; starts it once. */
    public static boolean on() {
        start();
        return running();
    }

    /** Whether a method upscales the world. */
    public static boolean running() {
        return Dlss.running();
    }

    /** The running method's name, for the player. */
    public static String name() {
        return "DLSS";
    }

    /** Why {@code method} can't run on this machine, for the player, or null when it can. */
    public static String unavailable(Upscaling method) {
        return method == Upscaling.DLSS ? Dlss.unavailable() : null;
    }

    /** The player's settings, or null before the render code first asks for an upscaler. */
    public static UpscaleSettings settings() {
        return settings;
    }

    /** How the world is upscaled to a {@code width} x {@code height} window, or null when it isn't. */
    public static Upscale upscale(int width, int height) {
        start();
        return Dlss.upscale(width, height);
    }

    /** What the method runs as besides its quality, such as DLSS's model; a change needs a new instance. */
    public static String variant() {
        return Dlss.variant();
    }

    /** An instance for {@code upscale}, of HDR colour or not, whose {@code alpha} the pack may still read. */
    public static UpscaleInstance create(Upscale upscale, int windowWidth, int windowHeight, boolean hdr,
            boolean alpha) {
        return Dlss.create(upscale, windowWidth, windowHeight, hdr, alpha);
    }

    /** Turns the method off until restart after {@code step} failed. */
    public static void fail(String step, RuntimeException failure) {
        Dlss.fail(step, failure);
    }

    /** Takes the settings page's settings; a change to what the method runs on rebuilds the targets. */
    public static void configure(UpscaleSettings next) {
        UpscaleSettings previous = settings;
        // a method that hasn't started reads what the page saved
        if (previous == null) return;
        settings = next;
        if (!next.rebuildsFrom(previous)) return;
        follow();
        Renderer.scheduleSwapChainUpdate();
    }

    /** Takes a library added since the last look, downloaded or copied. */
    public static void findLibraries() {
        if (!Dlss.findLibrary() || settings == null) return;
        boolean was = running();
        follow();
        if (running() != was) Renderer.scheduleSwapChainUpdate();
    }

    /** The sharpening the player wants, from 0 to 1. */
    public static float sharpness() {
        return settings == null ? 0.0F : settings.sharpness() / 100.0F;
    }

    /** What a pack loaded now writes its own motion for; nothing while neither upscaling nor Frame Generation runs. */
    public static ObjectMotion objectMotion() {
        return on() || FrameGeneration.usesMotion() ? settings.objectMotion() : ObjectMotion.OFF;
    }

    /** Whether the pack's passes after its TAA run at window size, after the upscale. */
    public static boolean postAtWindowSize() {
        return on() && settings.fullResPost();
    }

    /** Whether a pack loaded now takes the changes to its TAA settings. */
    public static boolean changesPackTaa() {
        return on() && settings.packTaa();
    }

    /** The player's offset to the mip bias, in levels. */
    public static float mipBiasOffset() {
        return settings == null ? 0.0F : settings.mipBias() / 4.0F;
    }

    /** Ends every method at VulkanMod's teardown, once each instance is released. */
    public static void shutdown() {
        Dlss.shutdown();
    }

    /** Reads the saved settings and follows them, or says why the method stays off. */
    private static void start() {
        if (settings != null) return;
        settings = ChimeraConfig.get().upscale();
        String why = unavailable(settings.method());
        if (why != null) LOGGER.warn("[chimera] {} off: {}", settings.method(), why);
        follow();
    }

    /** Runs the method the settings pick, where this machine and session allow, and no other. */
    private static void follow() {
        Dlss.follow(settings);
    }
}
