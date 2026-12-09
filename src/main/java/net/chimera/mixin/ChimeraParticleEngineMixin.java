// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.chimera.render.shader.ChimeraEntityBridge;
import net.chimera.render.vertex.ChimeraVertexFormats;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.texture.TextureManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.Predicate;

/**
 * Picks one particle program per ParticleEngine.render call from the sheets its filter accepts, as Iris on
 * NeoForge does. Reading the filter here covers the Fabulous call and other mods' calls too. For DLSS, the particle
 * sheets take each vertex's move, and each particle owns the vertices it draws.
 */
@Mixin(ParticleEngine.class)
public abstract class ChimeraParticleEngineMixin {
    private static final String RENDER = "render(Lnet/minecraft/client/renderer/LightTexture;"
            + "Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/culling/Frustum;"
            + "Ljava/util/function/Predicate;)V";

    @Inject(method = RENDER, at = @At("HEAD"), require = 1)
    private void chimera$particleCall(LightTexture lightTexture, Camera camera, float partialTick, Frustum frustum,
                                      Predicate<ParticleRenderType> sheets, CallbackInfo callback) {
        ChimeraEntityBridge.beginParticleCall(sheets);
    }

    /** The sheet sets its draw state; a builder on the same arena then takes the move, a mod's sheet's too. */
    @WrapOperation(method = RENDER, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/particle/"
            + "ParticleRenderType;begin(Lcom/mojang/blaze3d/vertex/Tesselator;"
            + "Lnet/minecraft/client/renderer/texture/TextureManager;)Lcom/mojang/blaze3d/vertex/BufferBuilder;"),
            require = 1)
    private BufferBuilder chimera$movingSheet(ParticleRenderType sheet, Tesselator tesselator,
                                              TextureManager textures, Operation<BufferBuilder> original) {
        BufferBuilder host = original.call(sheet, tesselator, textures);
        if (host == null) return null;
        ChimeraBufferBuilderAccessor began = (ChimeraBufferBuilderAccessor) host;
        boolean moving = ChimeraEntityBridge.movingParticles(began.chimera$format(), began.chimera$mode(),
                RenderSystem.getShader());
        return moving ? tesselator.begin(VertexFormat.Mode.QUADS, ChimeraVertexFormats.MOVING_PARTICLE) : host;
    }

    @WrapOperation(method = RENDER, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/particle/Particle;"
            + "render(Lcom/mojang/blaze3d/vertex/VertexConsumer;Lnet/minecraft/client/Camera;F)V"), require = 1)
    private void chimera$particleOwner(Particle particle, VertexConsumer consumer, Camera camera, float partialTick,
                                       Operation<Void> original) {
        Object replaced = ChimeraEntityBridge.swapOwner(particle);
        try {
            original.call(particle, consumer, camera, partialTick);
        } finally {
            ChimeraEntityBridge.swapOwner(replaced);
        }
    }
}
