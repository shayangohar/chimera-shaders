// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.chimera.render.ChimeraTextures;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.texture.DynamicTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** The lightmap re-uploads every tick; unbatched, each upload stalled the next submit on the GPU. */
@Mixin(LightTexture.class)
public abstract class ChimeraLightTextureMixin {
    @WrapOperation(method = "updateLightTexture", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/texture/DynamicTexture;upload()V"), require = 1)
    private void chimera$uploadInBatch(DynamicTexture texture, Operation<Void> original) {
        ChimeraTextures.uploadInBatch(texture, () -> original.call(texture));
    }
}
