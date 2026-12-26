// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.chimera.render.shader.FamilyBufferSource;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.BannerRenderer;
import net.minecraft.client.resources.model.Material;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.entity.BannerPatternLayers;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Makes one banner's patterns a batch group, as Iris's MixinBannerRenderer does, so the base draws before the
 * patterns that the level's batch order would otherwise put first.
 */
@Mixin(BannerRenderer.class)
public abstract class ChimeraBannerRendererMixin {
    private static final String RENDER_PATTERNS = "renderPatterns(Lcom/mojang/blaze3d/vertex/PoseStack;"
            + "Lnet/minecraft/client/renderer/MultiBufferSource;IILnet/minecraft/client/model/geom/ModelPart;"
            + "Lnet/minecraft/client/resources/model/Material;ZLnet/minecraft/world/item/DyeColor;"
            + "Lnet/minecraft/world/level/block/entity/BannerPatternLayers;Z)V";

    @WrapMethod(method = RENDER_PATTERNS)
    private static void chimera$group(PoseStack poses, MultiBufferSource buffers, int light, int overlay,
                                      ModelPart flag, Material base, boolean banner, DyeColor color,
                                      BannerPatternLayers patterns, boolean glint, Operation<Void> original) {
        boolean opened = FamilyBufferSource.startLevelGroup();
        try {
            original.call(poses, buffers, light, overlay, flag, base, banner, color, patterns, glint);
        } finally {
            if (opened) FamilyBufferSource.endLevelGroup();
        }
    }
}
