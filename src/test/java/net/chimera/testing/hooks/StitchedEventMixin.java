// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.testing.hooks;

import net.minecraft.client.renderer.texture.TextureAtlas;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Keeps an atlas's upload from telling NeoForge's mod loader, which a test hasn't started. */
@Mixin(TextureAtlas.class)
abstract class StitchedEventMixin {
    @Redirect(method = "upload", at = @At(value = "INVOKE", target = "Lnet/neoforged/neoforge/client/ClientHooks;"
            + "onTextureAtlasStitched(Lnet/minecraft/client/renderer/texture/TextureAtlas;)V"))
    private void test$tellNobody(TextureAtlas atlas) {
    }
}
