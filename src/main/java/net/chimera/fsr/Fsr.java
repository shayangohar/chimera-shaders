// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import net.chimera.config.ChimeraConfig;
import net.chimera.config.Upscaling;
import net.chimera.dlss.Ngx;
import net.chimera.framegen.FrameGeneration;
import net.chimera.framegen.FrameGenerationSettings;
import net.chimera.framegen.StartGuard;
import net.chimera.render.DeviceRequest;
import net.chimera.render.DriverRefusals;
import net.chimera.render.GraphicsCard;
import net.chimera.render.OptionalPart;
import net.chimera.upscale.Upscale;
import net.chimera.upscale.UpscaleQuality;
import net.chimera.upscale.UpscaleSettings;
import net.chimera.upscale.Upscaler;
import net.neoforged.fml.loading.FMLPaths;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.Vulkan;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.Platform;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * AMD's FSR on VulkanMod's device. Every device is ready for FSR 3.1, so AMD's libraries can be added without a
 * restart and load the first time the player picks FSR. FSR 4 runs where AMD's library offers it and the device was
 * made with what it needs, as every Radeon's is that offers it. A failure of FSR 4 leaves FSR 3.1, and any other turns
 * FSR off until restart.
 */
public final class Fsr {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    /** AMD frees a frame's image views three upscales later, while the GPU may still read them in a longer queue. */
    static final int MOST_QUEUED_FRAMES = 3;
    /** Smaller windows leave some of FSR's own images without a pixel. */
    private static final int MIN_OUTPUT = 32;
    /** FSR 4's upscales before a crash is no longer taken for its own: the longest queue has then finished one. */
    private static final int PROVING_UPSCALES = MOST_QUEUED_FRAMES + 2;
    private static final String NEEDS_WINDOWS = "FSR needs Windows, the only system AMD's library is for.";
    private static final String NEEDS_LIBRARIES = "FSR needs AMD's FSR libraries.";
    private static final String NEEDS_RADEON = "FSR 4.1 needs a Radeon RX 6000 or newer, or a recent Ryzen AI or Z2.";
    private static final String NEEDS_RESTART = "FSR 4 takes effect after a restart.";
    private static final String REFUSED = "The graphics driver refused what FSR 4 needs, or closed the game over it.";
    private static final String TURNED_OFF = "Turned off by fsr4=false in config/chimera.properties.";

    private static FsrApi api;
    /** What AMD's library offers here, the newest first; empty until it has loaded. */
    private static List<FsrApi.Version> versions = List.of();
    /** What FSR 4 needs of the device; null until that is made. */
    private static OptionalPart fsr4;
    private static Fsr4Picks fsr4Picks;
    /** Why FSR 4 is off until restart, for the player, once it has failed; else null. */
    private static String fsr4Failure;
    /** The version whose start the log last described. */
    private static FsrApi.Version reported;
    /** Upscales left before FSR 4 counts as started. */
    private static int proving;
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
        if (Platform.get() != Platform.WINDOWS) return NEEDS_WINDOWS;
        if (!found) return NEEDS_LIBRARIES;
        return queueBlock();
    }

    /** Why AMD's libraries can't take the frames VulkanMod queues, for the player; null when they can. */
    public static String queueBlock() {
        return queueFits() ? null : "FSR needs VulkanMod's Render queue size at " + MOST_QUEUED_FRAMES + " or less.";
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
            LOGGER.info("[chimera] FSR on: {}, version {}", settings.mode(), version());
        } else if (was) {
            reported = null;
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
        return version().name();
    }

    /** As {@link #variant}, for the settings page: null while FSR doesn't run. */
    public static String runs() {
        return running() ? variant() : null;
    }

    /**
     * Why FSR 4 can't run here, for the player, or null when it can. Until AMD's library has loaded only the device
     * speaks, which doesn't know every card without an FSR 4.
     */
    public static String fsr4Unavailable() {
        Fsr4Device.State device = Fsr4Device.state();
        if (device == Fsr4Device.State.OTHER_CARD) return NEEDS_RADEON;
        if (fsr4Failure != null) return fsr4Failure;
        if (!versions.isEmpty()) return fsr4Block(versions, device, Fsr4Device.missing());
        return device == Fsr4Device.State.READY ? null : deviceBlock(device, List.of());
    }

    /** Whether Auto runs FSR 4 after a restart, which only a card whose driver once refused needs. */
    public static boolean autoAwaitsRestart() {
        return NEEDS_RESTART.equals(fsr4Unavailable()) && Fsr4Device.hardware();
    }

    /** Why Auto doesn't run FSR 4 on a card it would, for the player; null where it does, a restart away or not. */
    public static String autoLacksFsr4() {
        return autoLacks(fsr4Unavailable());
    }

    /** As it, where {@code reason} is what stands against FSR 4, as Frame Generation has its own; null for nothing. */
    public static String autoLacks(String reason) {
        return Fsr4Device.hardware() && !NEEDS_RESTART.equals(reason) ? reason : null;
    }

    /** Whether this card isn't asked for what FSR 4 needs, until the player picks FSR 4 anew. */
    public static boolean fsr4Refused() {
        return REFUSED.equals(fsr4Unavailable());
    }

    /**
     * What FSR 4's shaders need, on {@code info} for {@code physical} where that is a Radeon with it, and for Frame
     * Generation's {@code frames} too. {@code stack} must outlast vkCreateDevice.
     */
    public static DeviceRequest.Part devicePart(VkPhysicalDevice physical, VkDeviceCreateInfo info,
            BooleanSupplier frames, MemoryStack stack) {
        return new DeviceRequest.Part() {
            @Override
            public boolean add() {
                boolean hardware = Fsr4Device.findHardware(physical);
                ChimeraConfig config = ChimeraConfig.get();
                // what a driver does under RenderDoc's layer says nothing of it alone
                String refusals = Ngx.renderDocLayer() ? "fsr4-renderdoc.refused" : "fsr4.refused";
                fsr4 = new OptionalPart(new DriverRefusals(folder().resolve(refusals)), GraphicsCard.of(physical));
                fsr4Picks = new Fsr4Picks(fsr4, hardware, config.upscale(), config.frameGeneration());
                Fsr4Device.Ask ask = !config.fsr4() ? Fsr4Device.Ask.NEVER
                        : FrameGeneration.startsPlain() ? Fsr4Device.Ask.IF_WANTED : Fsr4Device.Ask.ALWAYS;
                return Fsr4Device.enable(physical, info, fsr4, frames.getAsBoolean(), ask, stack);
            }

            @Override
            public void refused(int result) {
                Fsr4Device.refused(result);
            }

            @Override
            public void settled(boolean blamed) {
                if (fsr4.on()) fsr4.held();
                else if (!blamed) fsr4.cleared();
            }
        };
    }

    /** The player's settings as they are applied: a card that refused FSR 4 is asked again once it is picked anew. */
    public static void applied(UpscaleSettings upscaling) {
        if (fsr4Picks != null) fsr4Picks.applied(upscaling);
    }

    public static void applied(FrameGenerationSettings frames) {
        if (fsr4Picks != null) fsr4Picks.applied(frames);
    }

    private static FsrVersion picked() {
        UpscaleSettings settings = Upscaler.settings();
        return settings == null ? FsrVersion.AUTO : settings.fsrVersion();
    }

    /** The version to run now; null before AMD's library has loaded. */
    private static FsrApi.Version version() {
        return choose(versions, picked().on(Fsr4Device.hardware()), fsr4Unavailable() == null);
    }

    /** Whether FSR can be told of a colour image in {@code format}. */
    public static boolean reads(int format) {
        return FsrStruct.format(format) != 0;
    }

    /** An FSR upscaler for {@code upscale}; its alpha comes out as 1. */
    public static FsrContext create(Upscale upscale, int windowWidth, int windowHeight, boolean hdr) {
        if (api == null) throw new IllegalStateException("FSR is not loaded");
        FsrApi.Version version = version();
        guard.hold(version.name());
        try {
            FsrContext made = FsrContext.create(api, version, upscale.width(), upscale.height(), windowWidth,
                    windowHeight, hdr);
            proving = version.major() >= 4 ? PROVING_UPSCALES : 0;
            if (!version.equals(reported)) {
                reported = version;
                LOGGER.info("[chimera] {}", report().add("running", made.describe() + ", " + upscale.width() + "x"
                        + upscale.height() + " to " + windowWidth + "x" + windowHeight));
            }
            return made;
        } finally {
            // a card can hang on FSR 4's first frames as well as on its start
            if (proving == 0) guard.follow(false);
        }
    }

    /** One upscale has been recorded. */
    static void dispatched() {
        if (proving > 0 && --proving == 0) guard.follow(false);
    }

    /** What AMD's library met here and what Chimera made of it. */
    private static FsrReport report() {
        FsrVersion picked = picked();
        FsrReport report = new FsrReport("AMD FSR", FsrReport.card(Vulkan.getVkDevice().getPhysicalDevice()))
                .add("device", Fsr4Device.describe())
                .add("8-bit float model", Fsr4Device.hardware() ? "offered" : "not offered")
                .add("library", "FSR SDK " + FsrLibraries.VERSION + ", offers " + versions)
                .add("chosen", version() + ", for Version " + picked);
        boolean wanted = picked.on(Fsr4Device.hardware()) == FsrVersion.FSR4;
        return !wanted || fsr4Unavailable() == null ? report : report.add("no FSR 4", fsr4Unavailable());
    }

    /**
     * After {@code step} failed: leaves FSR 3.1 to run where AMD's library refused FSR 4, else turns FSR off until
     * restart, when a swapchain update rebuilds the pack at full size.
     */
    public static void fail(String step, RuntimeException failure) {
        if (!running) return;
        proving = 0;
        guard.follow(false);
        if (failure instanceof FsrApi.Refusal && version().major() >= 4) {
            fsr4Failure = "FSR 4.1 failed. Restart the game to retry.";
            LOGGER.warn("[chimera] FSR 4 off until restart, FSR 3.1 runs: {}", failure.getMessage());
            return;
        }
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
        proving = 0;
        if (fsr4 != null && fsr4.on()) fsr4.held();
        if (guard != null) guard.follow(false);
    }

    /** Loads AMD's libraries; false, with FSR off, when they don't load, hold no FSR 3 or crashed the last start. */
    private static boolean start() {
        if (!begin()) return false;
        turnedOff = null;
        try {
            FsrApi loaded = FsrApi.load(folder(), FsrLibraries.ALL,
                    FsrApi.Device.of(Vulkan.getVkDevice()));
            versions = loaded.versions();
            if (choose(versions, FsrVersion.FSR3, false) == null) {
                throw new IllegalStateException("no FSR 3 among " + versions);
            }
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

    /** Holds a new start mark; false, with FSR turned off, where the last start left one. */
    private static boolean begin() {
        guard = new StartGuard(folder().resolve("fsr.starting"));
        if (guard.begin()) return true;
        turnedOff = standDown(ChimeraConfig.get(), guard.left());
        return false;
    }

    /**
     * Off in {@code config} after a start that took the game down with {@code running}, and what the player reads of
     * it. FSR may be picked again; that start has no mark against it, and runs FSR 3.1 where the last ran FSR 4.
     */
    public static String standDown(ChimeraConfig config, String running) {
        config.setUpscaling(Upscaling.OFF);
        if (blamesFsr4(running)) config.setFsrVersion(FsrVersion.FSR3);
        LOGGER.warn("[chimera] FSR turned off: the game closed while it started, running '{}'", running);
        return closedOn(running);
    }

    /**
     * Whether the start mark {@code left} was for an FSR 4 that ran. AMD's swapchain is marked from the title screen
     * on, where another mod's crash is as likely, so its version stays.
     */
    public static boolean blamesFsr4(String left) {
        return !left.startsWith(FsrGenerator.SWAPCHAIN) && new FsrApi.Version(0, left).major() >= 4;
    }

    /** What the player reads after a start that took the game down with the start mark {@code left}. */
    public static String closedOn(String left) {
        return "Turned off: the game closed unexpectedly while FSR "
                + (blamesFsr4(left) ? "4 started. Version is now FSR 3.1." : "started.");
    }

    /** Why FSR 4 can't run on the game's {@code device}, for the player; null when it can. */
    static String fsr4Block(List<FsrApi.Version> versions, Fsr4Device.State device, List<String> missing) {
        if (device == Fsr4Device.State.OTHER_CARD) return NEEDS_RADEON;
        if (choose(versions, FsrVersion.FSR4, true).major() < 4) return "AMD's library has no FSR 4.1 for this card.";
        return deviceBlock(device, missing);
    }

    /** What stands against an FSR 4 that AMD's library offers, on a Radeon's {@code device}; null for nothing. */
    static String deviceBlock(Fsr4Device.State device, List<String> missing) {
        return switch (device) {
            case NOT_ASKED -> NEEDS_RESTART;
            case REFUSED -> REFUSED;
            case TURNED_OFF -> TURNED_OFF;
            default -> missing.isEmpty() ? null : "FSR 4 needs a newer AMD driver.";
        };
    }

    /**
     * The one of {@code versions}, newest first, to run for {@code wanted}: an FSR 4 only where {@code fsr4} says it
     * can, and else an FSR 3. A driver's own FSR 4 counts, which AMD vets for the card; its FSR 3 nobody has tried.
     */
    static FsrApi.Version choose(List<FsrApi.Version> versions, FsrVersion wanted, boolean fsr4) {
        boolean newest = fsr4 && wanted != FsrVersion.FSR3;
        return versions.stream().filter(version -> newest && version.major() == 4
                || version.major() == 3 && !version.driversOwn()).findFirst().orElse(null);
    }

    private static boolean queueFits() {
        return Renderer.getFramesNum() <= MOST_QUEUED_FRAMES;
    }
}
