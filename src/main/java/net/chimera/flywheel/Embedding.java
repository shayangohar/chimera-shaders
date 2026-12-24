// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's EmbeddedEnvironment, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.api.instance.InstanceType;
import dev.engine_room.flywheel.api.instance.Instancer;
import dev.engine_room.flywheel.api.instance.InstancerProvider;
import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.api.visualization.VisualEmbedding;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import net.minecraft.core.Vec3i;
import org.joml.Matrix3f;
import org.joml.Matrix3fc;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/** A structure that moves as one, such as a contraption: its instances share a transform set each frame. */
class Embedding implements VisualEmbedding {
    /** The slot of the composed transform in the engine's matrix block; never 0, which means no embedding. */
    final int matrixIndex;
    private final Embeddings owner;
    private final Vec3i renderOrigin;
    private final Embedding parent;
    private final Provider provider;
    private final Matrix4f pose = new Matrix4f();
    private final Matrix3f normal = new Matrix3f();
    private Light light;
    private volatile boolean deleted;

    /**
     * Where a structure on a ship has its light looked up.
     *
     * @param scene the ship's {@link LightSections.Scene}
     * @param space from the structure's space to the one the scene counts blocks in
     * @param sky   how much of the sky reaches the ship, 1 for all of it
     */
    record Light(int scene, Matrix4fc space, float sky) {
    }

    Embedding(Embeddings owner, Vec3i renderOrigin, Embedding parent, int matrixIndex, VisualOwner visual) {
        this.owner = owner;
        this.renderOrigin = renderOrigin;
        this.parent = parent;
        this.matrixIndex = matrixIndex;
        this.provider = new Provider(owner.instancers, this, visual);
    }

    @Override
    public void transforms(Matrix4fc pose, Matrix3fc normal) {
        this.pose.set(pose);
        this.normal.set(normal);
    }

    @Override
    public InstancerProvider instancerProvider() {
        return provider;
    }

    @Override
    public Vec3i renderOrigin() {
        return renderOrigin;
    }

    @Override
    public VisualEmbedding createEmbedding(Vec3i renderOrigin) {
        return owner.create(renderOrigin, this, provider.visual());
    }

    /**
     * This space for a block entity the pack knows by an id of its own, as one on a ship. A contraption's blocks keep
     * the contraption's.
     *
     * @param block the game's number for its block state
     */
    VisualizationContext forBlockEntity(int block) {
        if (!provider.visual().equals(VisualOwner.NONE)) return this;
        VisualOwner visual = provider.instancers().owners.blockEntity(block);
        Provider owned = new Provider(provider.instancers(), this, visual);
        return new VisualizationContext() {
            @Override
            public InstancerProvider instancerProvider() {
                return owned;
            }

            @Override
            public Vec3i renderOrigin() {
                return renderOrigin;
            }

            @Override
            public VisualEmbedding createEmbedding(Vec3i origin) {
                return owner.create(origin, Embedding.this, visual);
            }
        };
    }

    @Override
    public void delete() {
        deleted = true;
    }

    boolean deleted() {
        return deleted;
    }

    /** The transform from this embedding's space to the level's, through every parent. */
    void compose(Matrix4f pose, Matrix3f normal) {
        if (parent == null) {
            pose.set(this.pose);
            normal.set(this.normal);
        } else {
            parent.compose(pose, normal);
            pose.mul(this.pose);
            normal.mul(this.normal);
        }
    }

    /** Null for the level's light. */
    final void light(Light light) {
        this.light = light;
    }

    /** This embedding's light, or its nearest parent's that has one, seen from this embedding; null for the level's. */
    final Light light() {
        if (light != null || parent == null) return light;
        Light around = parent.light();
        return around == null ? null
                : new Light(around.scene, new Matrix4f(around.space).mul(pose), around.sky);
    }

    /** Hands out a visual's instancers in an embedding or in the level (null). */
    record Provider(Instancers instancers, Embedding embedding, VisualOwner visual) implements InstancerProvider {
        @Override
        public <I extends Instance> Instancer<I> instancer(InstanceType<I> type, Model model, int bias) {
            return instancers.instancer(new InstancerKey<>(embedding, visual, type, model, bias));
        }
    }
}
