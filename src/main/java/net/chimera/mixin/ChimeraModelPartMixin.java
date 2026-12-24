// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.List;
import net.chimera.render.vertex.ModelShape;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.SpriteCoordinateExpander;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/**
 * Hands a model part's cubes over whole where the builder takes them (ModelShape). A vertex at a time, as VulkanMod
 * writes them into any layout but the game's own, takes about seven times as long.
 */
@Mixin(ModelPart.class)
public abstract class ChimeraModelPartMixin {
    @Shadow @Final private List<ModelPart.Cube> cubes;

    @WrapMethod(method = "compile")
    private void chimera$wholeCubes(PoseStack.Pose pose, VertexConsumer into, int light, int overlay, int colour,
                                    Operation<Void> original) {
        if (!ModelShape.ON || !chimera$taken(pose, into, light, overlay, colour)) {
            original.call(pose, into, light, overlay, colour);
        }
    }

    @Unique
    private boolean chimera$taken(PoseStack.Pose pose, VertexConsumer into, int light, int overlay, int colour) {
        VertexConsumer builder = into;
        TextureAtlasSprite sprite = null;
        if (into instanceof SpriteCoordinateExpander) {
            ChimeraSpriteExpanderAccessor expander = (ChimeraSpriteExpanderAccessor) into;
            builder = expander.chimera$delegate();
            sprite = expander.chimera$sprite();
        }
        return builder instanceof ModelShape.Sink sink
                && sink.chimera$shapes(cubes, new int[] {colour}, pose, sprite, light, overlay);
    }
}
