// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.AbstractDhApiRenderDefinition;
import com.seibel.distanthorizons.api.interfaces.world.IDhApiLevelWrapper;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiAfterDhInitEvent;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeDeferredRenderEvent;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeRenderEvent;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiCancelableEventParam;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiEventParam;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;
import com.seibel.distanthorizons.api.objects.math.DhApiMat4f;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import net.chimera.ChimeraMod;
import net.chimera.render.ChimeraDevice;
import net.chimera.render.ChimeraRenderer;
import net.chimera.render.HiddenTerrain;
import net.chimera.render.PackLodInputs;
import net.chimera.render.PackLods;
import net.chimera.render.ResumedVariants;
import net.chimera.render.ShadowCullingFrustum;
import net.chimera.render.shader.ChimeraSkyBridge;
import net.chimera.render.shader.ChimeraTerrainPipelines;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.vulkanmod.gl.GlFramebuffer;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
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
    /** A player who looks at the world without LODs for a moment has them back at once. */
    private static final long REST_NANOS = 30_000_000_000L;

    private static final DistantHorizons LODS = new DistantHorizons();

    /** Set on the thread that starts mods. */
    private volatile boolean started;
    private LodSettings settings;
    private LodEngine engine;
    private int tries;
    private boolean asked;
    private boolean failed;
    private boolean told;
    private PackLods.Showing showing = PackLods.Showing.PLAIN;
    private boolean shaded = true;
    /** When the player last had Distant Horizons' rendering switched on, and whether it has been off for long. */
    private long wantedAt;
    private boolean resting;
    /** When LODs were last switched off, for {@link PackLods.Showing#NONE}. */
    private long restedAt;
    /** Whether the frame has shown the game's own view; a mirror's or a camera's has targets of its own. */
    private boolean viewed;
    /** Whether the pack that has the frame may draw its LODs. */
    private boolean packOpened;
    /** What Distant Horizons was asked for this frame, for its water to follow under a pack; null for none. */
    private Pass water;
    /** The same without a pack, for the fades into LODs to follow. */
    private Pass plain;
    /** What the level that began last asks for, should its shadow map need LODs. */
    private Supplier<Pass> level = () -> null;
    /** What Distant Horizons was asked for before the shadow map, whose opaque LODs are still to be drawn. */
    private Pass gathered;
    /** Distant Horizons wanted the game's clouds gone, as they would cover the LODs. */
    private boolean takesClouds;
    /** LODs found no room, and Distant Horizons takes them for uploaded. */
    private boolean missing;
    private boolean shortened;
    private long shortenedAt;

    private final PackLodSettings packSettings = new PackLodSettings();
    private final PackLodInputs.Distances distances = new PackDistances();

    private record Pass(DhApiMat4f view, DhApiMat4f projection, float partialTick, IDhApiLevelWrapper level) {
        void ask(boolean water) {
            DhApi.Delayed.renderProxy.renderLodPass(view, projection, partialTick, level, water);
        }

        void askToFade(boolean water) {
            DhApi.Delayed.renderProxy.renderVanillaFadePass(view, projection, partialTick, level, water);
        }
    }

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
                // a method reference would look the method up before start can catch that it has gone
                LODS.start(() -> DhApi.getApiMajorVersion());
            }
        });
        DhApi.events.bind(DhApiBeforeRenderEvent.class, new DhApiBeforeRenderEvent() {
            @Override
            public void beforeRender(DhApiCancelableEventParam<DhApiRenderParam> event) {
                if (!LODS.mayDraw(event.value.renderDefinition)) event.cancelEvent();
            }
        });
        DhApi.events.bind(DhApiBeforeDeferredRenderEvent.class, new DhApiBeforeDeferredRenderEvent() {
            @Override
            public void beforeRender(DhApiCancelableEventParam<DhApiRenderParam> event) {
                if (LODS.started && LODS.water == null) event.cancelEvent();
            }
        });
        PackLods.onWater(LODS::drawWater);
        PackLods.onShadows(new PackLods.Shadows() {
            @Override
            public void gather(ShadowCullingFrustum casting, int faces) {
                LODS.guarded(() -> LODS.gatherLods(casting, faces));
            }

            @Override
            public void cast(GraphicsPipeline pipeline, boolean water) {
                if (LODS.gathered != null) LODS.engine.cast(pipeline, water);
            }
        });
        NeoForge.EVENT_BUS.addListener(RenderFrameEvent.Pre.class, event -> {
            LODS.viewed = false;
            LODS.packOpened = false;
            LODS.water = null;
            LODS.plain = null;
            LODS.gathered = null;
            if (LODS.engine != null) LODS.engine.beginFrame();
        });
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, event -> {
            Minecraft minecraft = Minecraft.getInstance();
            LODS.tick(PackLods.showing(), !ChimeraTerrainPipelines.directionalShadingDisabled(),
                    minecraft.level != null, System.nanoTime());
            // an error before the player is in a world waits for one
            if (minecraft.player != null && LODS.tellsOfError()) {
                minecraft.gui.getChat().addMessage(Component.translatable("chimera.distantHorizons.stopped"));
            }
        });
    }

    /** An error thrown at Distant Horizons here would stop the game from starting. */
    void start(IntSupplier api) {
        guarded(() -> takeOver(api.getAsInt()));
    }

    private void takeOver(int api) {
        if (api != API) {
            DhMod.refuse(DhMod.Refusal.API);
            ChimeraMod.LOGGER.warn("[chimera] Distant Horizons {} has API {}, but Chimera draws its terrain through {}",
                    DhApi.getModVersion(), api, API);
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
        // a pack that came or went since the last tick
        if (showing != PackLods.showing()) return false;
        // it breaks the pass all the time, but may be loaded before it has the frame
        if (showing == PackLods.Showing.PACK) {
            packOpened = ChimeraRenderer.packDraws();
            return packOpened;
        }
        if (ResumedVariants.settled()) return true;
        engine.prepare();
        return false;
    }

    /**
     * Until the engine is in place, Distant Horizons would ask its own to draw. One that rests would drop the block
     * atlas, which Distant Horizons hands over only once.
     */
    boolean inPlace(AbstractDhApiRenderDefinition wanted) {
        if (resting || showing == PackLods.Showing.NONE) return false;
        if (wanted == engine) return true;
        // Distant Horizons puts an engine in place at the start of a frame
        if (!asked && engine != null) offer();
        return false;
    }

    /**
     * Once a client tick, on the render thread.
     *
     * @param shaded whether the game shades the sides of blocks, which LODs keep as they were built
     */
    void tick(PackLods.Showing world, boolean shaded, boolean inWorld, long now) {
        if (!started || engine == null && failed) {
            // mods start before ticks do, so it never will; the first pack may have counted on it
            follow(false, inWorld);
            return;
        }
        guarded(() -> {
            if (engine == null) {
                makeEngine();
                wantedAt = now;
            }
            // the player's own switch, as Chimera may hold it off
            boolean wanted = !failed && settings.rendering().getTrueValue();
            follow(wanted, inWorld);
            boolean built = show(failed ? PackLods.Showing.NONE : wanted ? world : PackLods.Showing.PLAIN, now);
            renew(built, shaded, now);
            if (showing == PackLods.Showing.PACK) packSettings.hold();
            engine.tick(!inWorld || resting || showing == PackLods.Showing.NONE);
            ResumedVariants.wantForLods(inWorld && draws() && showing == PackLods.Showing.PLAIN);
            fitMemory(inWorld, now);
        });
    }

    private void makeEngine() {
        settings = LodSettings.read();
        engine = new LodEngine(settings, owner);
        if (!ChimeraDevice.dynamicRendering()) {
            DhMod.refuse(DhMod.Refusal.DRIVER);
            throw new IllegalStateException("the graphics driver has no VK_KHR_dynamic_rendering");
        }
        offer();
    }

    /** Shortens the distance in a world whose LODs don't fit; the next one may have fewer. */
    private void fitMemory(boolean inWorld, long now) {
        if (inWorld) {
            if (missing && (!shortened || now - shortenedAt >= SHORTEN_NANOS)) shorten(now);
            return;
        }
        missing = false;
        if (shortened) settings.chunkDistance().clearValue();
        shortened = false;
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

    /** Has the pack load again to see Distant Horizons, or to forget it; at once where no frame of a world waits. */
    private void follow(boolean wanted, boolean inWorld) {
        boolean changed = wanted ? PackLodInputs.follow(distances) : PackLodInputs.leave();
        if (changed && !inWorld && ChimeraRenderer.loadedPack() != null) ChimeraRenderer.reloadPack();
    }

    /**
     * Has the LODs drawn another way. Where they aren't, Distant Horizons' own switch is held off, with which the
     * game's fog comes back. Each way has them built differently, so they are all built again.
     *
     * @return whether they are built again
     */
    private boolean show(PackLods.Showing next, long now) {
        boolean rested = showing == PackLods.Showing.NONE;
        if (next == showing || rested && now - restedAt < HOLD_NANOS) return false;
        showing = next;
        missing = false;
        engine.show(next);
        if (next == PackLods.Showing.NONE) {
            restedAt = now;
            settings.rendering().setValue(false, NAME);
        } else if (rested) {
            settings.rendering().clearValue();
        }
        DhApi.Delayed.renderProxy.setDeferTransparentRendering(next == PackLods.Showing.PACK);
        if (next == PackLods.Showing.PACK) {
            packSettings.hold();
        } else {
            packSettings.release();
            PackLods.release();
        }
        DhApi.Delayed.renderProxy.clearRenderDataCache();
        return true;
    }

    /** Has all LODs built again, unless they just were, where they are shaded or kept another way. */
    private void renew(boolean built, boolean shaded, long now) {
        // one pack may follow another with no tick between them
        if (rest(now) || !built && shaded != this.shaded) DhApi.Delayed.renderProxy.clearRenderDataCache();
        this.shaded = shaded;
    }

    /**
     * Keeps nothing of what Distant Horizons goes on building while the player has its rendering switched off.
     *
     * @return whether that changed, so that all are to be built again
     */
    private boolean rest(long now) {
        if (settings.rendering().getTrueValue()) wantedAt = now;
        boolean off = now - wantedAt >= REST_NANOS;
        // another way of drawing them, just begun, would have the engine keep them
        if (off || resting) engine.show(off ? PackLods.Showing.NONE : showing);
        boolean changed = off != resting;
        resting = off;
        return changed;
    }

    /** A level starts, which may be another view's. Its shadow map, if any, comes before its sky. */
    public static void beginLevel(Matrix4f view, Matrix4f projection, float partialTick) {
        LODS.level = () -> pass(view, projection, partialTick);
    }

    /** Null outside a world that Distant Horizons knows. */
    private static Pass pass(Matrix4f view, Matrix4f projection, float partialTick) {
        IDhApiLevelWrapper level = DhApi.Delayed.worldProxy.worldLoaded()
                ? DhApi.Delayed.worldProxy.getSinglePlayerLevel() : null;
        return level == null ? null : new Pass(converted(view), converted(projection), partialTick, level);
    }

    /** Asks for the frame's LODs before the shadow map, once for both, as the pack has them cast shadows. */
    private void gatherLods(ShadowCullingFrustum casting, int faces) {
        if (showing != PackLods.Showing.PACK || viewed) return;
        Pass pass = level.get();
        Minecraft minecraft = Minecraft.getInstance();
        if (pass == null || minecraft.level == null) return;
        engine.gather(() -> pass.ask(false), casting, faces, minecraft.gameRenderer.getMainCamera().getPosition(),
                minecraft.level);
        // asked again after the sky, if this came too early to draw
        if (viewed) gathered = pass;
    }

    /**
     * The start of a frame's terrain. Distant Horizons is always asked, as it also frees and uploads its buffers
     * here; {@link #mayDraw} decides whether it draws.
     */
    public static void drawLods(Matrix4f view, Matrix4f projection, float partialTick) {
        if (!LODS.started || LODS.engine == null) return;
        LODS.guarded(() -> LODS.drawOpaque(view, projection, partialTick));
    }

    private void drawOpaque(Matrix4f view, Matrix4f projection, float partialTick) {
        Pass pass = gathered;
        gathered = null;
        // another view has what this frame's own drew
        boolean own = pass != null || !viewed;
        PackLods pack = showing == PackLods.Showing.PACK && own ? ChimeraRenderer.getMainPass().lods() : null;
        if (pack != null) pack.beginFrame();
        if (pass != null) {
            engine.drawGathered();
        } else {
            // another view leaves this to the frame's own, whose water still needs the culling
            if (own) engine.gatherNone();
            pass = pass(view, projection, partialTick);
            if (pass != null) pass.ask(false);
        }
        if (own && showing == PackLods.Showing.PLAIN) plain = pass;
        if (pack == null) return;
        pack.settle();
        if (packOpened) water = pass;
    }

    /**
     * After the game's solid terrain, and with {@code water} again after its water: Distant Horizons says whether the
     * player wants either faded into the LODs.
     */
    public static void fade(boolean water) {
        if (LODS.plain == null) return;
        LODS.guarded(() -> {
            GlFramebuffer.ensureDrawFramebufferRendering();
            // a view within this one has targets of its own
            if (HiddenTerrain.drawsToMainDepth()) LODS.plain.askToFade(water);
        });
    }

    /** The second part of a frame that {@link #drawOpaque} began, which only a pack has. */
    private void drawWater() {
        if (water == null) return;
        guarded(() -> water.ask(true));
        water = null;
    }

    /** Whether Distant Horizons has this engine draw, or will once it can; its switch is held off while resting. */
    private boolean draws() {
        return started && engine != null && settings.rendering().getValue();
    }

    /** Whether the game's water borders on Distant Horizons', which is as clear as vanilla's. */
    public static boolean matchesWater() {
        return LODS.showing == PackLods.Showing.PLAIN && LODS.draws();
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

    /** The game's clouds come back while Distant Horizons draws nothing, such as under a pack without LODs. */
    boolean cloudsHidden() {
        // a pack's own choice for the game's goes first, as in Iris
        return takesClouds && draws() && settings.boxes().getValue() && settings.clouds().getValue()
                && ChimeraSkyBridge.packCloudStatus() == null;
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

    /** Whether to tell the player that distant terrain is off for good: once, unless the settings page says why. */
    boolean tellsOfError() {
        boolean tells = failed && !told && DhMod.refusal() == null;
        told = failed;
        return tells;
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
