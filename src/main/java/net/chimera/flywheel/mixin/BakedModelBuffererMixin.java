// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.chimera.flywheel.BakedBlocks;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.client.model.data.ModelData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Names the block each of Flywheel's baked block models is tessellated for; a partial model bakes with air. */
@Mixin(targets = "dev.engine_room.flywheel.lib.model.baked.BakedModelBufferer", remap = false)
abstract class BakedModelBuffererMixin {
    @WrapOperation(method = {"bufferModel", "bufferBlocks"}, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/block/ModelBlockRenderer;tesselateBlock("
                    + "Lnet/minecraft/world/level/BlockAndTintGetter;"
                    + "Lnet/minecraft/client/resources/model/BakedModel;"
                    + "Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;"
                    + "Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;"
                    + "ZLnet/minecraft/util/RandomSource;JI"
                    + "Lnet/neoforged/neoforge/client/model/data/ModelData;"
                    + "Lnet/minecraft/client/renderer/RenderType;)V"), require = 2)
    private static void chimera$tessellate(ModelBlockRenderer renderer, BlockAndTintGetter level, BakedModel model,
                                           BlockState state, BlockPos pos, PoseStack poseStack,
                                           VertexConsumer consumer, boolean checkSides, RandomSource random,
                                           long seed, int overlay, ModelData data, RenderType renderType,
                                           Operation<Void> original) {
        BakedBlocks.begin(state.isAir() ? null : state, poseStack.last().pose());
        try {
            original.call(renderer, level, model, state, pos, poseStack, consumer, checkSides, random, seed,
                    overlay, data, renderType);
        } finally {
            BakedBlocks.end();
        }
    }
}
