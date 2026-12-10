// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import net.chimera.flywheel.Fixtures.Dot;
import net.chimera.flywheel.Fixtures.DotType;
import net.minecraft.core.Vec3i;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

/** A frame slot's buffers hold what the frame draws, and are only rewritten where something changed. */
final class SlotDataTest {
    private static final int STALE = 0x5741_4C45;

    private final Instancers instancers = new Instancers();
    private final Embeddings embeddings = new Embeddings(instancers);
    private final UniformBlock block = new UniformBlock();
    private final List<Memory> memories = new ArrayList<>();
    private final DotType type = new DotType(4);

    /** Mapped memory that starts with no room at all. */
    private final class Memory implements SlotData.Buffer {
        private long address;
        private long bytes;

        Memory() {
            memories.add(this);
        }

        @Override
        public boolean ensure(long needed) {
            if (needed <= bytes) return false;
            MemoryUtil.nmemFree(address);
            address = MemoryUtil.nmemCallocChecked(1, needed);
            bytes = needed;
            return true;
        }

        @Override
        public long address() {
            return address;
        }

        int word(long index) {
            return MemoryUtil.memGetInt(address + index * 4);
        }

        void spoil(long index) {
            MemoryUtil.memPutInt(address + index * 4, STALE);
        }
    }

    private SlotData slot() {
        return new SlotData(new Memory(), new Memory(), new Memory(), new Memory(), new Memory());
    }

    private Dot dot(PackedInstancer<Dot> instancer, int value) {
        Dot dot = instancer.createInstance();
        dot.value = value;
        return dot;
    }

    private PackedInstancer<Dot> instancer(int bias) {
        return instancers.instancer(Fixtures.key(type, Fixtures.model(Fixtures.mesh(100 * (bias + 1), 4)), bias));
    }

    private void frame(SlotData slot) {
        embeddings.flush();
        instancers.prepare();
        slot.sync(block, instancers, embeddings);
    }

    @AfterEach
    void free() {
        memories.forEach(memory -> MemoryUtil.nmemFree(memory.address));
        block.free();
        embeddings.delete();
        instancers.delete();
    }

    @Test
    void aSlotCopiesWhatChangedSinceItsOwnLastTurn() {
        PackedInstancer<Dot> first = instancer(0);
        PackedInstancer<Dot> second = instancer(1);
        Dot one = dot(first, 1);
        dot(first, 2);
        Dot three = dot(second, 3);
        SlotData even = slot();
        SlotData odd = slot();
        Memory evens = (Memory) even.instances;
        Memory odds = (Memory) odd.instances;

        frame(even);
        assertEquals(0, first.base);
        assertEquals(first.capacityWords(), second.base, "one instancer's span follows the other's");
        assertEquals(1, evens.word(0));
        assertEquals(2, evens.word(1));
        assertEquals(3, evens.word(second.base));

        three.value = 30;
        three.setChanged();
        frame(odd);
        assertEquals(1, odds.word(0), "a slot's first turn copies everything");
        assertEquals(30, odds.word(second.base));

        evens.spoil(0);
        frame(even);
        assertEquals(STALE, evens.word(0), "nothing changed there, so nothing was copied");
        assertEquals(30, evens.word(second.base), "changed while the other slot had its turn");

        one.value = 10;
        one.setChanged();
        frame(odd);
        frame(even);
        assertEquals(10, evens.word(0));
    }

    @Test
    void aSpanThatMovesIsCopiedAgain() {
        PackedInstancer<Dot> first = instancer(0);
        PackedInstancer<Dot> second = instancer(1);
        dot(first, 1);
        dot(second, 3);
        SlotData slot = slot();
        frame(slot);
        int before = second.base;

        for (int i = 0; i < 40; i++) dot(first, 100 + i);
        frame(slot);
        assertEquals(first.capacityWords(), second.base);
        assertEquals(true, second.base > before, "the first instancer grew past its span");
        assertEquals(3, ((Memory) slot.instances).word(second.base), "unchanged, but it moved");
        assertEquals(139, ((Memory) slot.instances).word(40));
    }

    @Test
    void anInstancerThatStopsDrawingGivesItsSpanUp() {
        PackedInstancer<Dot> first = instancer(0);
        PackedInstancer<Dot> second = instancer(1);
        Dot gone = dot(first, 1);
        dot(second, 3);
        SlotData slot = slot();
        frame(slot);

        gone.delete();
        first.compact();
        frame(slot);
        assertEquals(0, second.base);
        assertEquals(3, ((Memory) slot.instances).word(0));
        assertEquals(second.capacityWords(), instancers.instanceWords());
    }

    @Test
    void meshesAreCopiedWhenThePoolChanges() {
        dot(instancer(0), 1);
        SlotData slot = slot();
        Memory vertices = (Memory) slot.vertices;
        Memory indices = (Memory) slot.indices;
        frame(slot);
        assertEquals(100F, MemoryUtil.memGetFloat(vertices.address()));
        assertEquals(3, indices.word(3));

        vertices.spoil(0);
        frame(slot);
        assertEquals(STALE, vertices.word(0), "the pool did not change");

        dot(instancer(1), 2);
        frame(slot);
        assertEquals(100F, MemoryUtil.memGetFloat(vertices.address()));
        assertEquals(200F, MemoryUtil.memGetFloat(vertices.address() + 4L * MeshPool.VERTEX_BYTES));
    }

    @Test
    void uniformsAndEmbeddingsAreCopiedEveryFrame() {
        SlotData slot = slot();
        Embedding ship = embeddings.create(Vec3i.ZERO, null);
        ship.transforms(new Matrix4f().translation(7, 0, 0), new Matrix3f());
        block.set(FlwUniform.PARTIAL_TICK, 0.25F);
        frame(slot);
        long pose = slot.embeddings.address() + (long) ship.matrixIndex * Embeddings.MATRIX_BYTES;
        assertEquals(7F, MemoryUtil.memGetFloat(pose + 12 * 4));
        assertEquals(0.25F, MemoryUtil.memGetFloat(slot.uniforms.address() + FlwUniform.PARTIAL_TICK.offset()));

        ship.transforms(new Matrix4f().translation(9, 0, 0), new Matrix3f());
        block.set(FlwUniform.PARTIAL_TICK, 0.5F);
        frame(slot);
        assertEquals(9F, MemoryUtil.memGetFloat(pose + 12 * 4));
        assertEquals(0.5F, MemoryUtil.memGetFloat(slot.uniforms.address() + FlwUniform.PARTIAL_TICK.offset()));
    }

    @Test
    void anEmptyEngineStillFillsEveryBuffer() {
        SlotData slot = slot();
        frame(slot);
        for (Memory memory : memories) assertEquals(true, memory.bytes > 0, "a descriptor needs a range");
    }
}
