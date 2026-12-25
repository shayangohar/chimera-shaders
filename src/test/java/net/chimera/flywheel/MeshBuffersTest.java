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

/** The pool's meshes are copied for the GPU as they come, and into new buffers when those before them move. */
final class MeshBuffersTest {
    private final Fixtures.Ids ids = new Fixtures.Ids();
    private final Instancers instancers = new Instancers(ids, () -> ids.entities);
    private final DotType type = new DotType(4);
    private final List<Memory> memories = new ArrayList<>();
    private final MeshBuffers<Memory> meshes = new MeshBuffers<>(Memory::new);

    private final class Memory implements WrittenMemory {
        private long address;
        private long room;
        private long written;

        Memory() {
            memories.add(this);
        }

        @Override
        public boolean ensure(long bytes) {
            if (room >= bytes) return false;
            MemoryUtil.nmemFree(address);
            address = MemoryUtil.nmemCallocChecked(1, bytes * 2);
            room = bytes * 2;
            return true;
        }

        @Override
        public void wrote(long offset, long bytes) {
            written += bytes;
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
        assertEquals(4L * MeshPool.VERTEX_BYTES, vertices.written, "the pool did not change");

        instancer(1);
        frame();
        assertSame(vertices, meshes.vertices);
        assertEquals(8L * MeshPool.VERTEX_BYTES, vertices.written, "only the new mesh");
        assertEquals(200F, MemoryUtil.memGetFloat(vertices.address() + 4L * MeshPool.VERTEX_BYTES));

        instancer(2);
        frame();
        assertEquals(20L * MeshPool.VERTEX_BYTES, vertices.written, "outgrown, so all three again");
        assertEquals(100F, MemoryUtil.memGetFloat(vertices.address()));
        assertEquals(300F, MemoryUtil.memGetFloat(vertices.address() + 8L * MeshPool.VERTEX_BYTES));
    }

    @Test
    void aNewLayoutTakesNewBuffers() {
        instancer(0);
        frame();
        Memory vertices = meshes.vertices;
        ids.version = new Object();
        frame();
        assertNotSame(vertices, meshes.vertices, "frames still drawing keep the old one");
        assertEquals(100F, MemoryUtil.memGetFloat(meshes.vertices.address()));
    }
}
