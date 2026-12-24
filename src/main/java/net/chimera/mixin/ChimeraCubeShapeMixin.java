// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.render.vertex.ModelShape;
import net.minecraft.client.model.geom.ModelPart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** Keeps what is the same about a cube in every frame. */
@Mixin(ModelPart.Cube.class)
public abstract class ChimeraCubeShapeMixin implements ModelShape.Holder {
    @Unique
    private ModelShape chimera$shape;

    @Override
    public ModelShape chimera$shape() {
        if (chimera$shape == null) chimera$shape = ModelShape.of((ModelPart.Cube) (Object) this);
        return chimera$shape;
    }
}
