// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.render.vertex.ModelBox;
import net.minecraft.client.model.geom.ModelPart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** Keeps what is the same about a cube in every frame. */
@Mixin(ModelPart.Cube.class)
public abstract class ChimeraModelBoxMixin implements ModelBox.Holder {
    @Unique
    private ModelBox chimera$box;

    @Override
    public ModelBox chimera$box() {
        if (chimera$box == null) chimera$box = ModelBox.of((ModelPart.Cube) (Object) this);
        return chimera$box;
    }
}
