// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.render.vertex.ModelShape;
import net.minecraft.client.renderer.block.model.BakedQuad;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** Keeps what is the same about an item's face in every frame. */
@Mixin(BakedQuad.class)
public abstract class ChimeraQuadShapeMixin implements ModelShape.Holder {
    @Unique
    private ModelShape chimera$shape;
    @Unique
    private boolean chimera$shaped;

    @Override
    public ModelShape chimera$shape() {
        if (!chimera$shaped) {
            chimera$shape = ModelShape.of((BakedQuad) (Object) this);
            chimera$shaped = true;
        }
        return chimera$shape;
    }
}
