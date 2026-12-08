// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import net.chimera.shaderpack.ObjectMotionOutput;
import net.vulkanmod.vulkan.shader.Uniforms;
import net.vulkanmod.vulkan.util.MappedBuffer;
import org.joml.Matrix4f;

/** The values a program writing DLSS's object motion reads from its DynamicTransforms block (ObjectMotionOutput). */
public final class ObjectMotionUniforms {
    private static final MappedBuffer CLIP = new MappedBuffer(64);
    private static final MappedBuffer PREVIOUS_CLIP = new MappedBuffer(64);

    private ObjectMotionUniforms() {}

    /** Must run before any pipeline that declares them is built. */
    public static void register() {
        Uniforms.mat4f_uniformMap.put(ObjectMotionOutput.CLIP, () -> CLIP);
        Uniforms.mat4f_uniformMap.put(ObjectMotionOutput.PREVIOUS_CLIP, () -> PREVIOUS_CLIP);
    }

    /** This frame's player space to clip now and last frame, each scaled so its divide gives render pixels. */
    static void set(Matrix4f clip, Matrix4f previousClip) {
        put(CLIP, clip);
        put(PREVIOUS_CLIP, previousClip);
    }

    /** Column-major, as std140 lays out a mat4. */
    private static void put(MappedBuffer target, Matrix4f matrix) {
        for (int component = 0; component < 16; component++) {
            target.putFloat(component * 4, matrix.get(component / 4, component % 4));
        }
    }
}
