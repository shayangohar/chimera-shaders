// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.AbstractDhApiRenderDefinition;
import com.seibel.distanthorizons.api.interfaces.world.IDhApiLevelWrapper;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiAfterDhInitEvent;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeRenderEvent;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiCancelableEventParam;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiEventParam;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;
import com.seibel.distanthorizons.api.objects.math.DhApiMat4f;
import net.chimera.ChimeraMod;
import net.chimera.render.ChimeraDevice;
import net.chimera.render.ChimeraRenderer;
import net.chimera.render.HiddenTerrain;
import net.chimera.render.ResumedVariants;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.vulkanmod.gl.GlFramebuffer;
import org.joml.Matrix4f;

/**
 * Puts Chimera's engine into Distant Horizons and says when it draws. Distant Horizons' own OpenGL engine never does:
 * VulkanMod drops its draws. Only loaded beside a version {@link DhMod#supported}.
 */
public final class DistantHorizons {
    /** Shown in Distant Horizons' settings beside those that Chimera holds. */
    private static final String NAME = "Chimera";
    /** The major version of its API, which changes when an engine written for it might no longer work. */
    private static final int API = 7;
    /** How often to put the engine back when something else took its place. */
    private static final int TRIES = 3;
    private static final int LEAST_CHUNKS = 32;
    /** Long enough for what is out of reach to be let go of. */
    private static final long SHORTEN_NANOS = 10_000_000_000L;
    /** Distant Horizons would keep its quick switch locked if its other one were let go of within half a second. */
    private static final long HOLD_NANOS = 1_000_000_000L;

    private static final DistantHorizons LODS = new DistantHorizons();

    /** Set on the thread that starts mods. */
    private volatile boolean started;
    private LodSettings settings;
    private LodEngine engine;
    private int tries;
    private boolean asked;
    private boolean failed;
    /** While a shader pack draws the world, or the engine failed, LODs are neither kept nor drawn. */
    private boolean resting;
    private long restedAt;
    /** Whether the frame has shown the game's own view; a mirror's or a camera's has targets of its own. */
    private boolean viewed;
    /** Distant Horizons wanted the game's clouds gone, as they would cover the LODs. */
    private boolean takesClouds;
    /** LODs found no room, and Distant Horizons takes them for uploaded. */
    private boolean missing;
    private boolean shortened;
    private long shortenedAt;

    private final LodEngine.Owner owner = new LodEngine.Owner() {
        @Override
        public void failed(Throwable failure) {
            fail(failure);
        }

        @Override
        public void outOfMemory() {
            missing = true;
        }
    };

    DistantHorizons() {
    }

    public static void register() {
        DhApi.events.bind(DhApiAfterDhInitEvent.class, new DhApiAfterDhInitEvent() {
            @Override
            public void afterDistantHorizonsInit(DhApiEventParam<Void> event) {
                LODS.start();
            }
        });
        DhApi.events.bind(DhApiBeforeRenderEvent.class, new DhApiBeforeRenderEvent() {
            @Override
            public void beforeRender(DhApiCancelableEventParam<DhApiRenderParam> event) {
                if (!LODS.mayDraw(event.value.renderDefinition)) event.cancelEvent();
            }
        });
        NeoForge.EVENT_BUS.addListener(RenderFrameEvent.Pre.class, event -> LODS.viewed = false);
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class,
                event -> LODS.tick(ChimeraRenderer.loadedPack() != null, Minecraft.getInstance().level != null,
                        System.nanoTime()));
    }

    /** An error thrown at Distant Horizons here would stop the game from starting. */
    void start() {
        guarded(this::takeOver);
    }

    private void takeOver() {
        if (DhApi.getApiMajorVersion() != API) {
            ChimeraMod.LOGGER.warn("[chimera] Distant Horizons {} has API {}, but Chimera draws its terrain through {}",
                    DhApi.getModVersion(), DhApi.getApiMajorVersion(), API);
            return;
        }
        // before any world, so that its own engine never draws a frame
        DhApi.Delayed.renderProxy.setUseDhRenderInjections(false);
        started = true;
    }

    private boolean mayDraw(AbstractDhApiRenderDefinition wanted) {
        // with an API that Chimera leaves alone, whatever Distant Horizons does is its own affair
        if (!started) return true;
        try {
            return inPlace(wanted) && opensMainView();
        } catch (RuntimeException | LinkageError failure) {
            fail(failure);
            return false;
        }
    }

    /**
     * Once a frame, as the engine writes its buffers once. The first LODs wait some frames for the pipelines that what
     * follows them needs, as they break the main pass.
     */
    private boolean opensMainView() {
        // what the next draw would do, after something closed the pass
        GlFramebuffer.ensureDrawFramebufferRendering();
        if (viewed || !HiddenTerrain.drawsToMainDepth()) return false;
        viewed = true;
        if (ResumedVariants.settled()) return true;
        engine.prepare();
        return false;
    }

    /** Until the engine is in place, Distant Horizons would ask its own to draw. */
    boolean inPlace(AbstractDhApiRenderDefinition wanted) {
        if (resting) return false;
        if (wanted == engine) return true;
        // Distant Horizons puts an engine in place at the start of a frame
        if (!asked && engine != null) offer();
        return false;
    }

    /** Once a client tick, on the render thread. */
    void tick(boolean pack, boolean inWorld, long now) {
        if (!started || engine == null && failed) return;
        guarded(() -> {
            if (engine == null) {
                settings = LodSettings.read();
                engine = new LodEngine(settings, owner);
                if (!ChimeraDevice.dynamicRendering()) {
                    throw new IllegalStateException("the graphics driver has no VK_KHR_dynamic_rendering");
                }
                offer();
            }
            rest(failed || pack, now);
            engine.tick(!inWorld || resting);
            ResumedVariants.wantForLods(inWorld && draws());
            if (inWorld) {
                if (missing && (!shortened || now - shortenedAt >= SHORTEN_NANOS)) shorten(now);
                return;
            }
            missing = false;
            if (shortened) settings.chunkDistance().clearValue();
            shortened = false;
        });
    }

    /** Asks for the engine to be used, after Distant Horizons' own, which it queued as it started. */
    private void offer() {
        if (tries++ == TRIES) {
            fail(new IllegalStateException("another mod keeps taking the engine's place"));
            return;
        }
        asked = true;
        DhApi.Delayed.renderProxy.setRenderDefinitionOverrideAsync(engine, NAME).thenAccept(result -> {
            asked = false;
            if (!result.success) fail(new IllegalStateException(result.message));
        });
    }

    /**
     * Turns Distant Horizons' rendering off or on again as its own switch does, with which the game's fog comes and
     * goes too. What was built meanwhile was not kept, so it is all built again.
     */
    private void rest(boolean rest, long now) {
        if (rest == resting || !rest && now - restedAt < HOLD_NANOS) return;
        resting = rest;
        missing = false;
        engine.rest(rest);
        if (rest) {
            restedAt = now;
            settings.rendering().setValue(false, NAME);
        } else {
            settings.rendering().clearValue();
        }
        DhApi.Delayed.renderProxy.clearRenderDataCache();
    }

    /**
     * The start of a frame's terrain. Distant Horizons is always asked, as it also frees and uploads its buffers
     * here; {@link #mayDraw} decides whether it draws.
     */
    public static void drawLods(Matrix4f view, Matrix4f projection, float partialTick) {
        if (!LODS.started || LODS.engine == null || !DhApi.Delayed.worldProxy.worldLoaded()) return;
        LODS.guarded(() -> {
            IDhApiLevelWrapper level = DhApi.Delayed.worldProxy.getSinglePlayerLevel();
            if (level == null) return;
            DhApi.Delayed.renderProxy.renderLodPass(converted(view), converted(projection), partialTick, level, false);
        });
    }

    /** Whether Distant Horizons has this engine draw, or will once it can; its switch is held off while resting. */
    private boolean draws() {
        return started && engine != null && settings.rendering().getValue();
    }

    /**
     * Distant Horizons turns the game's clouds off in the player's options, once and for good. Says whether to leave
     * the option alone, as {@link #hidesClouds} sees to it.
     */
    public static boolean takeClouds() {
        return LODS.cloudsTaken();
    }

    boolean cloudsTaken() {
        takesClouds = started;
        return started;
    }

    public static boolean hidesClouds() {
        return LODS.cloudsHidden();
    }

    /** The game's clouds come back where Distant Horizons' own don't draw, such as under a shader pack. */
    boolean cloudsHidden() {
        return takesClouds && draws() && settings.boxes().getValue() && settings.clouds().getValue();
    }

    private void guarded(Runnable work) {
        try {
            work.run();
        } catch (RuntimeException | LinkageError failure) {
            fail(failure);
        }
    }

    private void fail(Throwable failure) {
        if (failed) return;
        failed = true;
        ChimeraMod.LOGGER.error("[chimera] Distant Horizons' terrain is off until the game restarts, after an error",
                failure);
    }

    /** LODs no longer fit in memory: shows fewer until the player leaves the world. */
    private void shorten(long now) {
        missing = false;
        int chunks = settings.chunkDistance().getValue();
        if (chunks <= LEAST_CHUNKS) return;
        shortened = true;
        shortenedAt = now;
        int fewer = Math.max(LEAST_CHUNKS, chunks * 3 / 4);
        ChimeraMod.LOGGER.warn("[chimera] LODs {} chunks away don't fit in memory, so Distant Horizons' distance is {}"
                + " in this world", chunks, fewer);
        settings.chunkDistance().setValue(fewer, NAME);
        // sections that found no room would stay away otherwise
        DhApi.Delayed.renderProxy.clearRenderDataCache();
    }

    private static DhApiMat4f converted(Matrix4f matrix) {
        return new DhApiMat4f(new float[]{matrix.m00(), matrix.m10(), matrix.m20(), matrix.m30(),
                matrix.m01(), matrix.m11(), matrix.m21(), matrix.m31(),
                matrix.m02(), matrix.m12(), matrix.m22(), matrix.m32(),
                matrix.m03(), matrix.m13(), matrix.m23(), matrix.m33()});
    }
}
