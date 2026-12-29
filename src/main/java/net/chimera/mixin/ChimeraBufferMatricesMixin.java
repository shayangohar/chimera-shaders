// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.renderer.ShaderInstance;
import net.vulkanmod.compat.sable.render.SublevelRenderScope;
import net.vulkanmod.compat.sable.veil.VeilShaderProgramAccess;
import net.vulkanmod.render.VBO;
import net.vulkanmod.vulkan.shader.CustomUniformMatrices;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Draws a mod's vertex buffer where the mod put it. A mod that calls VertexBuffer.draw has usually set RenderSystem's
 * shader and its matrices, as Immersive Vehicles does for its cars, but VulkanMod draws with whatever came last.
 */
@Mixin(value = VBO.class, remap = false)
public abstract class ChimeraBufferMatricesMixin {
    @Shadow
    public abstract void drawWithShader(Matrix4f modelView, Matrix4f projection, ShaderInstance shader);

    /** VulkanMod does see to Sable's ships and to Veil's programs. */
    @WrapMethod(method = "draw()V")
    private void chimera$withItsMatrices(Operation<Void> original) {
        ShaderInstance shader = RenderSystem.getShader();
        if (shader == null || shader.MODEL_VIEW_MATRIX == null || shader.PROJECTION_MATRIX == null
                || SublevelRenderScope.isActive() || VeilShaderProgramAccess.isWrapper(shader)) {
            original.call();
            return;
        }
        Matrix4f modelView = new Matrix4f();
        Matrix4f projection = new Matrix4f();
        CustomUniformMatrices.copy(shader.MODEL_VIEW_MATRIX, modelView, "ModelViewMat");
        CustomUniformMatrices.copy(shader.PROJECTION_MATRIX, projection, "ProjMat");
        drawWithShader(modelView, projection, shader);
    }
}
