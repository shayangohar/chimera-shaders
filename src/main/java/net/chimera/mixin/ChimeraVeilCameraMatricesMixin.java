// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import foundry.veil.api.client.render.shader.block.ShaderBlock;
import net.chimera.render.shader.VeilCamera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/** Keeps Veil's camera up to date though no program has its block (VeilCamera). */
@Pseudo
@Mixin(targets = "foundry.veil.api.client.render.CameraMatrices", remap = false)
public abstract class ChimeraVeilCameraMatricesMixin {
    @ModifyExpressionValue(method = {"update", "updateRenderSystem", "restore"}, at = @At(value = "INVOKE",
            target = "Lfoundry/veil/api/client/render/VeilRenderSystem;getBlock("
                    + "Lfoundry/veil/api/client/render/VeilShaderBufferLayout;)"
                    + "Lfoundry/veil/api/client/render/shader/block/ShaderBlock;"), require = 0)
    private ShaderBlock<?> chimera$withoutBlock(ShaderBlock<?> block) {
        return VeilCamera.NoBlock.instead(block);
    }
}
