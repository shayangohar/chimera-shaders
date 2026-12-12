// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryUtil;

/** The values of the {@link FlwUniform}s for one view, laid out as the shaders' block. */
final class UniformBlock {
    private long address = MemoryUtil.nmemCallocChecked(1, FlwUniform.MOTION_BYTES);

    /** Copies last frame's clocks after the block, then where last frame's embedding matrices start; before a write. */
    void keepLastClocks(int previousEmbeddings) {
        long tail = address + FlwUniform.BYTES;
        MemoryUtil.memCopy(address + FlwUniform.TICKS.offset(), tail, FlwUniform.CLOCK_BYTES);
        MemoryUtil.memPutInt(tail + FlwUniform.CLOCK_BYTES, previousEmbeddings);
    }

    void set(FlwUniform uniform, Matrix4fc matrix) {
        matrix.getToAddress(at(uniform, FlwUniform.Type.MAT4));
    }

    void set(FlwUniform uniform, float value) {
        MemoryUtil.memPutFloat(at(uniform, FlwUniform.Type.FLOAT), value);
    }

    void set(FlwUniform uniform, float x, float y) {
        long at = at(uniform, FlwUniform.Type.VEC2);
        MemoryUtil.memPutFloat(at, x);
        MemoryUtil.memPutFloat(at + 4, y);
    }

    void set(FlwUniform uniform, float x, float y, float z, float w) {
        long at = at(uniform, FlwUniform.Type.VEC4);
        MemoryUtil.memPutFloat(at, x);
        MemoryUtil.memPutFloat(at + 4, y);
        MemoryUtil.memPutFloat(at + 8, z);
        MemoryUtil.memPutFloat(at + 12, w);
    }

    /** For an int or a uint. */
    void setInt(FlwUniform uniform, int value) {
        MemoryUtil.memPutInt(at(uniform, uniform.type == FlwUniform.Type.UINT ? FlwUniform.Type.UINT
                : FlwUniform.Type.INT), value);
    }

    void setInts(FlwUniform uniform, int x, int y, int z, int w) {
        long at = at(uniform, FlwUniform.Type.IVEC4);
        MemoryUtil.memPutInt(at, x);
        MemoryUtil.memPutInt(at + 4, y);
        MemoryUtil.memPutInt(at + 8, z);
        MemoryUtil.memPutInt(at + 12, w);
    }

    /** A value of another type would overwrite the uniforms beside this one. */
    private long at(FlwUniform uniform, FlwUniform.Type type) {
        if (uniform.type != type) throw new IllegalArgumentException(uniform + " is a " + uniform.type);
        return address + uniform.offset();
    }

    /** The Flywheel block followed by the optional motion fields. */
    long address() {
        return address;
    }

    void free() {
        MemoryUtil.nmemFree(address);
        address = 0;
    }
}
