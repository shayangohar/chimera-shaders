// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's EngineImpl, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.backend.Engine;
import dev.engine_room.flywheel.api.backend.RenderContext;
import dev.engine_room.flywheel.api.task.Plan;
import dev.engine_room.flywheel.api.visualization.VisualEmbedding;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.List;
import java.util.function.Consumer;
import net.chimera.render.ShadowCullingFrustum;
import net.chimera.render.shader.InstancedPasses;
import net.minecraft.client.Camera;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.Vec3i;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.phys.Vec3;

/** Flywheel's engine for one level: it keeps the instances and hands each frame's draws to a {@link Drawer}. */
final class FlywheelEngine implements Engine {
    /** Instances are placed relative to an origin that follows the camera in steps this long, in blocks. */
    private static final int ORIGIN_STEP = 256;

    final Instancers instancers;
    final Embeddings embeddings;
    final LightSections light = new LightSections();
    private final LightSections.Source lightSource;
    private final Drawer drawer;
    private final Runnable idsChanged;
    private final Consumer<RuntimeException> onFailure;
    private boolean failed;
    private final Context levelContext;
    private BlockPos renderOrigin = BlockPos.ZERO;
    /** The shadow pass prepared this frame ahead of Flywheel's ordinary draw. */
    private Frame prepared;

    /** What a frame draws, read on the render thread while it draws. */
    record Frame(RenderContext context, Vec3i renderOrigin, List<InstancedDraw> draws, Instancers instancers,
                 Embeddings embeddings, LightSections light) {
    }

    /** Puts an engine's frames on screen. */
    interface Drawer {
        default boolean motion() {
            return false;
        }

        /** Updates the frame uniforms and uploads once, before either pass reads the slot. */
        void prepare(Frame frame);

        /** Culls the frame's instances against the camera and {@code volume}, with no render pass open. */
        default void cull(Frame frame, ShadowCullingFrustum volume) {
        }

        void drawShadowCasters(Frame frame, InstancedPasses.Casters casters);

        void draw(Frame frame);

        /** Draws the block-breaking overlay over the instances being broken. */
        void drawCrumbling(Frame frame, List<CrumblingBlock> blocks);

        void delete();
    }

    /**
     * {@code lightSource} is the level's light, for the shaders' lookups; {@code idsChanged} must have Flywheel make
     * the visuals again, once new pack ids leave some with wrong ones; {@code onFailure} hears of the first draw that
     * throws, and the engine draws nothing after it.
     */
    FlywheelEngine(Drawer drawer, Instancers instancers, LightSections.Source lightSource, Runnable idsChanged,
                   Consumer<RuntimeException> onFailure) {
        this.drawer = drawer;
        this.instancers = instancers;
        this.lightSource = lightSource;
        this.idsChanged = idsChanged;
        this.onFailure = onFailure;
        embeddings = new Embeddings(instancers);
        levelContext = new Context(VisualOwner.NONE);
    }

    /** Flywheel shares this across visuals. {@link EntityVisualizers} gives each owner the pack knows its own. */
    @Override
    public Context createVisualizationContext() {
        return levelContext;
    }

    final class Context implements VisualizationContext {
        private final Embedding.Provider provider;

        Context(VisualOwner visual) {
            provider = new Embedding.Provider(instancers, null, visual);
        }

        Context forEntity(String name) {
            return new Context(instancers.owners.entity(name));
        }

        Context forBlockEntity(int block) {
            return new Context(instancers.owners.blockEntity(block));
        }

        @Override
        public Embedding.Provider instancerProvider() {
            return provider;
        }

        @Override
        public Vec3i renderOrigin() {
            return renderOrigin;
        }

        @Override
        public VisualEmbedding createEmbedding(Vec3i origin) {
            return embeddings.create(origin, null, provider.visual());
        }
    }

    @Override
    public Plan<RenderContext> createFramePlan() {
        return instancers.framePlan();
    }

    @Override
    public Vec3i renderOrigin() {
        return renderOrigin;
    }

    @Override
    public boolean updateRenderOrigin(Camera camera) {
        return moveOrigin(camera.getPosition());
    }

    /** Recentres on the camera once it is a step away; true tells Flywheel to rebuild its visuals. */
    boolean moveOrigin(Vec3 camera) {
        if (camera.distanceToSqr(renderOrigin.getX(), renderOrigin.getY(), renderOrigin.getZ())
                <= ORIGIN_STEP * ORIGIN_STEP) {
            return false;
        }
        renderOrigin = BlockPos.containing(camera);
        instancers.clear();
        embeddings.clear();
        return true;
    }

    @Override
    public void lightSections(LongSet sections) {
        light.request(sections);
    }

    @Override
    public void onLightUpdate(SectionPos section, LightLayer layer) {
        light.updated(section.asLong());
    }

    @Override
    public void render(RenderContext context) {
        guarded(() -> {
            Frame frame = prepared;
            prepared = null;
            // Flywheel passes the same context to every call in a frame, and a fresh one each frame
            if (frame == null || frame.context() != context) {
                if (instancers.owners.changed()) idsChanged.run();
                boolean motion = drawer.motion();
                light.prepare(lightSource);
                embeddings.flush(motion, light);
                frame = frame(context, instancers.prepare(motion));
                drawer.prepare(frame);
            }
            ShadowCullingFrustum volume = InstancedPasses.cullVolume();
            if (volume != null) {
                prepared = frame;
                drawer.cull(frame, volume);
                return;
            }
            InstancedPasses.Casters casters = InstancedPasses.casters();
            if (casters != null) {
                prepared = frame;
                drawer.drawShadowCasters(frame, casters);
            } else {
                drawer.draw(frame);
            }
        });
    }

    @Override
    public void renderCrumbling(RenderContext context, List<CrumblingBlock> blocks) {
        // the frame plan may still be running here, so this only reads what the last render prepared
        guarded(() -> drawer.drawCrumbling(frame(context, instancers.draws()), blocks));
    }

    private Frame frame(RenderContext context, List<InstancedDraw> draws) {
        return new Frame(context, renderOrigin, draws, instancers, embeddings, light);
    }

    /** A failed draw must not take the frame down with it: Flywheel's own drawing takes over instead. */
    private void guarded(Runnable draw) {
        if (failed) return;
        try {
            draw.run();
        } catch (RuntimeException e) {
            failed = true;
            onFailure.accept(e);
        } catch (LinkageError e) {
            // a Flywheel whose API differs from the one this was built against
            failed = true;
            onFailure.accept(new IllegalStateException("Flywheel's API is not the one Chimera was built for", e));
        }
    }

    @Override
    public void delete() {
        drawer.delete();
        instancers.delete();
        embeddings.delete();
        light.delete();
    }
}
