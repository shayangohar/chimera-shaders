// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.testing.AppliedMixins;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class QuadIndicesTest {
    /** Vanilla's and Sodium's. Zephyr Starlight takes a triangle's middle corner for its quad's right angle. */
    private static final int[] TWO_QUADS = {0, 1, 2, 2, 3, 0, 4, 5, 6, 6, 7, 4};

    @Test
    void aQuadSplitsIntoTheTrianglesItHasUnderIris() throws Exception {
        Class<?> indices = new AppliedMixins(List.of("net.chimera.mixin.ChimeraQuadIndicesMixin"))
                .load("net.vulkanmod.vulkan.memory.AutoIndexBuffer");
        ByteBuffer shorts = (ByteBuffer) indices.getMethod("genQuadIndices", int.class).invoke(null, 8);
        ByteBuffer ints = (ByteBuffer) indices.getMethod("genIntQuadIndices", int.class).invoke(null, 8);
        try {
            assertEquals(TWO_QUADS.length * Short.BYTES, shorts.remaining());
            assertEquals(TWO_QUADS.length * Integer.BYTES, ints.remaining());
            for (int i = 0; i < TWO_QUADS.length; i++) {
                assertEquals(TWO_QUADS[i], shorts.getShort(i * Short.BYTES), "short index " + i);
                assertEquals(TWO_QUADS[i], ints.getInt(i * Integer.BYTES), "int index " + i);
            }
        } finally {
            MemoryUtil.memFree(shorts);
            MemoryUtil.memFree(ints);
        }
    }
}
