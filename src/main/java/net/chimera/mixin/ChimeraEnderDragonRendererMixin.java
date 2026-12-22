// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.chimera.render.shader.ChimeraEntityBridge;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EnderDragonRenderer;
import org.spongepowered.asm.mixin.Mixin;

/** A crystal's beam, the dragon's or a crystal's own, carries the pack's end_crystal_beam id, as in Iris. */
@Mixin(EnderDragonRenderer.class)
public abstract class ChimeraEnderDragonRendererMixin {
    @WrapMethod(method = "renderCrystalBeams")
    private static void chimera$beamId(float x, float y, float z, float partialTick, int tickCount, PoseStack poses,
                                       MultiBufferSource buffers, int light, Operation<Void> original) {
        ChimeraEntityBridge.withEntityId("minecraft:end_crystal_beam",
                () -> original.call(x, y, z, partialTick, tickCount, poses, buffers, light));
    }
}
