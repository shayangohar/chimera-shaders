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
    private static final MappedBuffer CAMERA_MOVE = new MappedBuffer(16);

    private ObjectMotionUniforms() {}

    /** Must run before any pipeline that declares them is built. */
    public static void register() {
        Uniforms.mat4f_uniformMap.put(ObjectMotionOutput.CLIP, () -> CLIP);
        Uniforms.mat4f_uniformMap.put(ObjectMotionOutput.PREVIOUS_CLIP, () -> PREVIOUS_CLIP);
        Uniforms.vec4f_uniformMap.put(ObjectMotionOutput.CAMERA_MOVE, () -> CAMERA_MOVE);
    }

    /** Player space to clip, now and last frame, each scaled so its divide gives render pixels; the camera's move. */
    static void set(Matrix4f clip, Matrix4f previousClip, double moveX, double moveY, double moveZ) {
        put(CLIP, clip);
        put(PREVIOUS_CLIP, previousClip);
        CAMERA_MOVE.putFloat(0, (float) moveX);
        CAMERA_MOVE.putFloat(4, (float) moveY);
        CAMERA_MOVE.putFloat(8, (float) moveZ);
    }

    private static void put(MappedBuffer target, Matrix4f matrix) {
        for (int component = 0; component < 16; component++) {
            target.putFloat(component * 4, matrix.get(component / 4, component % 4));
        }
    }
}
