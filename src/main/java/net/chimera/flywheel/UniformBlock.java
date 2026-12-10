// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryUtil;

/** The values of the {@link FlwUniform}s for one view, laid out as the shaders' block. */
final class UniformBlock {
    private long address = MemoryUtil.nmemCallocChecked(1, FlwUniform.BYTES);

    void set(FlwUniform uniform, Matrix4fc matrix) {
        matrix.getToAddress(address + uniform.offset());
    }

    void set(FlwUniform uniform, float value) {
        MemoryUtil.memPutFloat(address + uniform.offset(), value);
    }

    void set(FlwUniform uniform, float x, float y) {
        set(uniform, x);
        MemoryUtil.memPutFloat(address + uniform.offset() + 4, y);
    }

    void set(FlwUniform uniform, float x, float y, float z, float w) {
        set(uniform, x, y);
        MemoryUtil.memPutFloat(address + uniform.offset() + 8, z);
        MemoryUtil.memPutFloat(address + uniform.offset() + 12, w);
    }

    void setInt(FlwUniform uniform, int value) {
        MemoryUtil.memPutInt(address + uniform.offset(), value);
    }

    void setInts(FlwUniform uniform, int x, int y, int z, int w) {
        setInt(uniform, x);
        MemoryUtil.memPutInt(address + uniform.offset() + 4, y);
        MemoryUtil.memPutInt(address + uniform.offset() + 8, z);
        MemoryUtil.memPutInt(address + uniform.offset() + 12, w);
    }

    /** {@link FlwUniform#BYTES} of block. */
    long address() {
        return address;
    }

    void free() {
        MemoryUtil.nmemFree(address);
        address = 0;
    }
}
