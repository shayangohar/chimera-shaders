// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.ArrayList;
import java.util.List;
import net.chimera.flywheel.Fixtures.DotType;
import net.chimera.render.WrittenMemory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

/** The pool's meshes are copied for the GPU once each time the pool changes, into new buffers each time. */
final class MeshBuffersTest {
    private final Instancers instancers = new Instancers();
    private final DotType type = new DotType(4);
    private final List<Memory> memories = new ArrayList<>();
    private final MeshBuffers<Memory> meshes = new MeshBuffers<>(Memory::new);

    private final class Memory implements WrittenMemory {
        private long address;

        Memory() {
            memories.add(this);
        }

        @Override
        public boolean ensure(long bytes) {
            MemoryUtil.nmemFree(address);
            address = MemoryUtil.nmemCallocChecked(1, bytes);
            return true;
        }

        @Override
        public long address() {
            return address;
        }
    }

    private void instancer(int bias) {
        instancers.instancer(Fixtures.key(type, Fixtures.model(Fixtures.mesh(100 * (bias + 1), 4)), bias))
                .createInstance();
    }

    private void frame() {
        instancers.prepare(false);
        meshes.sync(instancers.meshes);
    }

    @AfterEach
    void free() {
        memories.forEach(memory -> MemoryUtil.nmemFree(memory.address));
        instancers.delete();
    }

    @Test
    void thePoolIsCopiedOnlyWhenItChanges() {
        instancer(0);
        frame();
        Memory vertices = meshes.vertices;
        assertEquals(100F, MemoryUtil.memGetFloat(vertices.address()));
        assertEquals(3, MemoryUtil.memGetInt(meshes.indices.address() + 3L * Integer.BYTES));

        frame();
        assertSame(vertices, meshes.vertices, "the pool did not change");

        instancer(1);
        frame();
        assertNotSame(vertices, meshes.vertices, "frames still drawing keep the old buffers");
        assertEquals(100F, MemoryUtil.memGetFloat(meshes.vertices.address()));
        assertEquals(200F, MemoryUtil.memGetFloat(meshes.vertices.address() + 4L * MeshPool.VERTEX_BYTES));
    }
}
