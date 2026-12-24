// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.mojang.blaze3d.vertex.VertexFormat;
import net.chimera.render.shader.VeilPrograms;
import net.minecraft.client.renderer.ShaderInstance;
import net.vulkanmod.render.VBO;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Draws a vertex buffer with a Veil program as Minecraft would, every value set, and leaves out the draw when
 * VulkanMod could not convert the program, which would crash the game.
 */
@Mixin(value = VBO.class, remap = false)
public abstract class ChimeraVeilDrawMixin {
    @Shadow
    private VertexFormat.Mode mode;

    @Inject(method = "drawWithShader(Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;"
            + "Lnet/minecraft/client/renderer/ShaderInstance;)V", at = @At("HEAD"), cancellable = true)
    private void chimera$leaveOut(Matrix4f modelView, Matrix4f projection, ShaderInstance shader, CallbackInfo ci) {
        if (!VeilPrograms.drawable(shader)) ci.cancel();
    }

    /** Only Veil programs come this way, once the matrices they had are saved. */
    @Inject(method = "drawWithShader(Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;"
            + "Lnet/minecraft/client/renderer/ShaderInstance;)V", at = @At(value = "INVOKE",
            target = "Lnet/vulkanmod/compat/sable/veil/VeilProgramDraws;prepare("
                    + "Lnet/minecraft/client/renderer/ShaderInstance;Lcom/mojang/blaze3d/vertex/VertexFormat;Z"
                    + "Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;)Lnet/vulkanmod/vulkan/shader/GraphicsPipeline;"))
    private void chimera$setDefaults(Matrix4f modelView, Matrix4f projection, ShaderInstance shader, CallbackInfo ci) {
        VeilPrograms.setDefaults(shader, this.mode, modelView, projection);
    }
}
