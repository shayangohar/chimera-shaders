// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import com.mojang.blaze3d.shaders.Uniform;
import java.nio.FloatBuffer;
import net.vulkanmod.vulkan.shader.CustomUniformMatrices;
import net.vulkanmod.vulkan.shader.CustomUniformSource;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/** Draws whose mod sets the shader's uniforms itself to place them. */
public final class SelfPlacedDraws {
    public interface Draw {
        void at(Matrix4f modelView, Matrix4f projection);
    }

    private SelfPlacedDraws() {}

    /**
     * Runs {@code draw} with the matrices in the uniforms. {@code chunkOffset}, null for none, goes into the model
     * view, as VulkanMod's versions of Minecraft's shaders leave it out. The mod may draw again, so its values are
     * put back.
     */
    public static void draw(Uniform modelView, Uniform projection, Uniform chunkOffset, Draw draw) {
        Matrix4f place = new Matrix4f();
        Matrix4f lens = new Matrix4f();
        CustomUniformMatrices.copy(modelView, place, "ModelViewMat");
        CustomUniformMatrices.copy(projection, lens, "ProjMat");
        Vector3f offset = offset(chunkOffset);
        if (offset.equals(0, 0, 0)) {
            draw.at(place, lens);
            return;
        }
        chunkOffset.set(0F, 0F, 0F);
        try {
            draw.at(new Matrix4f(place).translate(offset), lens);
        } finally {
            chunkOffset.set(offset);
            modelView.set(place);
        }
    }

    private static Vector3f offset(Uniform chunkOffset) {
        // another library's uniform may have no buffer to read; its shader is converted and adds the offset itself
        if (chunkOffset instanceof CustomUniformSource) return new Vector3f();
        FloatBuffer values = chunkOffset == null ? null : chunkOffset.getFloatBuffer();
        return values == null ? new Vector3f() : new Vector3f(values.get(0), values.get(1), values.get(2));
    }
}
