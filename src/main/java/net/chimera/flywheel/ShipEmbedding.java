// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import dev.ryanhcode.sable.neoforge.mixinterface.compatibility.flywheel.EmbeddedEnvironmentExtension;
import net.minecraft.core.Vec3i;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/** An embedding Sable tells of the ship it is on, as it tells Flywheel's own. Loads only where Sable is installed. */
final class ShipEmbedding extends Embedding implements EmbeddedEnvironmentExtension {
    private ShipEmbedding(Embeddings owner, Vec3i renderOrigin, Embedding parent, int matrixIndex,
                          VisualOwner visual) {
        super(owner, renderOrigin, parent, matrixIndex, visual);
    }

    static Embedding create(Embeddings owner, Vec3i renderOrigin, Embedding parent, int matrixIndex,
                            VisualOwner visual) {
        return new ShipEmbedding(owner, renderOrigin, parent, matrixIndex, visual);
    }

    /** Sable asks every frame, beside the transforms; its scene 0 is the level. */
    @Override
    public void sable$setLightingInfo(Matrix4fc space, int scene, float sky) {
        light(scene == 0 ? null : new Light(scene, new Matrix4f(space), sky));
    }
}
