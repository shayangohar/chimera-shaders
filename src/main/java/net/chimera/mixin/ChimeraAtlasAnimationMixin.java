// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.chimera.render.sprite.AnimatedAtlas;
import net.chimera.render.sprite.AtlasAnimations;
import net.chimera.render.sprite.AtlasStorage;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/** Runs an atlas's vanilla animations on the GPU; the game's loop runs the tickers that are left. */
@Mixin(TextureAtlas.class)
public abstract class ChimeraAtlasAnimationMixin implements AnimatedAtlas {
    @Shadow
    private List<TextureAtlasSprite.Ticker> animatedTextures;

    @Unique
    private final AtlasAnimations chimera$animations = new AtlasAnimations();

    // not required: with another mod's loop in its place, every ticker runs as before
    @ModifyExpressionValue(method = "cycleAnimationFrames", require = 0, at = @At(value = "FIELD",
            target = "Lnet/minecraft/client/renderer/texture/TextureAtlas;animatedTextures:Ljava/util/List;",
            opcode = Opcodes.GETFIELD))
    private List<TextureAtlasSprite.Ticker> chimera$animate(List<TextureAtlasSprite.Ticker> tickers) {
        return chimera$animations.tick((TextureAtlas) (Object) this, tickers);
    }

    @Inject(method = "cycleAnimationFrames", at = @At("RETURN"))
    private void chimera$afterLoop(CallbackInfo info) {
        chimera$animations.afterLoop((TextureAtlas) (Object) this, !animatedTextures.isEmpty());
    }

    // nor here: without the image it asks for, the atlas stays on the CPU
    @WrapOperation(method = "upload", require = 0, at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/platform/TextureUtil;prepareImage(IIII)V"))
    private void chimera$prepareImage(int id, int mipLevel, int width, int height, Operation<Void> original,
                                      @Local(argsOnly = true) SpriteLoader.Preparations stitched) {
        AtlasStorage.prepare(((TextureAtlas) (Object) this).location(), id, stitched,
                () -> original.call(id, mipLevel, width, height));
    }

    /** Each stitch starts here, and so does the atlas's end. */
    @Inject(method = "clearTextureData", at = @At("HEAD"))
    private void chimera$clearAnimations(CallbackInfo info) {
        chimera$animations.release();
    }

    @Override
    public void chimera$releaseAnimations() {
        chimera$animations.release();
    }
}
