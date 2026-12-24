// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.chimera.flywheel.Fixtures.Dot;
import net.chimera.flywheel.Fixtures.DotType;
import net.chimera.render.WrittenMemory;
import net.minecraft.core.SectionPos;
import net.minecraft.core.Vec3i;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.system.MemoryUtil;

/** A frame slot's buffers hold what the frame draws, and are only rewritten where something changed. */
final class SlotDataTest {
    private static final int STALE = 0x5741_4C45;

    private final Fixtures.Ids ids = new Fixtures.Ids();
    private final Instancers instancers = new Instancers(ids, () -> ids.entities);
    private final Embeddings embeddings = new Embeddings(instancers);
    private final UniformBlock block = new UniformBlock();
    private final List<Memory> memories = new ArrayList<>();
    private final DotType type = new DotType(4);

    private final LightSections light = new LightSections();

    /** Mapped memory with some room to start with, replaced by just enough when that runs out. */
    private final class Memory implements WrittenMemory {
        private long address;
        private long bytes;

        Memory(long room) {
            memories.add(this);
            ensure(room);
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

    /** A slot whose buffers never need replacing in these tests. */
    private SlotData<Memory> slot() {
        return slot(1 << 16);
    }

    private SlotData<Memory> slot(long room) {
        return new SlotData<>(() -> new Memory(room));
    }

    private Dot dot(PackedInstancer<Dot> instancer, int value) {
        Dot dot = instancer.createInstance();
        dot.value = value;
        return dot;
    }

    private PackedInstancer<Dot> instancer(int bias) {
        return instancers.instancer(Fixtures.key(type, Fixtures.model(Fixtures.mesh(100 * (bias + 1), 4)), bias));
    }

    private void frame(SlotData<Memory> slot) {
        embeddings.flush(false, light);
        instancers.prepare(false);
        slot.sync(block, instancers, embeddings, light);
    }

    @AfterEach
    void free() {
        memories.forEach(memory -> MemoryUtil.nmemFree(memory.address));
        block.free();
        embeddings.delete();
        instancers.delete();
        light.delete();
    }

    @Test
    void previousPosesFollowSurvivorsBetweenSlotsAndNewInstancesHaveNoHistory() {
        PackedInstancer<Dot> dots = instancer(0);
        Dot first = dot(dots, 10);
        Dot second = dot(dots, 20);
        SlotData<Memory> even = slot(0);
        SlotData<Memory> odd = slot(0);
        Embedding train = embeddings.create(Vec3i.ZERO, null, VisualOwner.NONE);
        train.transforms(new Matrix4f().translation(5, 0, 0), new Matrix3f());
        embeddings.flush(true, light);
        instancers.prepare(true);
        even.sync(block, instancers, embeddings, light);
        assertEquals(0, dots.previousCount);
        first.delete();
        second.value = 21;
        second.setChanged();
        dot(dots, 30);
        dots.compact();
        train.transforms(new Matrix4f().translation(7, 0, 0), new Matrix3f());
        embeddings.flush(true, light);
        instancers.prepare(true);
        odd.sync(block, instancers, embeddings, light);
        assertEquals(21, odd.instances.word(dots.base));
        assertEquals(30, odd.instances.word(dots.base + 1));
        assertEquals(1, odd.draws.word(7), "only the survivor has a previous position");
        assertEquals(20, odd.instances.word(odd.draws.word(6)));
        int previous = embeddings.previousOffset() + train.matrixIndex;
        assertEquals(5F, Float.intBitsToFloat(odd.embeddings.word(previous * Embeddings.MATRIX_BYTES / 4 + 12)));
        embeddings.flush(true, light);
        instancers.prepare(true);
        even.sync(block, instancers, embeddings, light);
        assertEquals(2, even.draws.word(7));
        assertEquals(dots.base, even.draws.word(6), "unchanged data is shared by both times");
        assertEquals(21, even.instances.word(dots.base));
        instancers.clear();
        dot(dots, 40);
        instancers.prepare(true);
        assertEquals(0, dots.previousCount, "render origin moved");
        frame(even);
        assertEquals(dots.capacityWords(), instancers.instanceWords(), "motion off");
        assertEquals(0, embeddings.previousOffset());
    }

    @Test
    void theOverlaysRoomGrowsToWhatItWantedAtTheNextCopy() {
        dot(instancer(0), 1);
        SlotData<Memory> slot = slot(0);
        frame(slot);
        assertEquals((1L + SlotData.EXTRA_DRAWS) * SlotData.DRAW_STEP, slot.draws.bytes);
        slot.wantExtraDraws(SlotData.EXTRA_DRAWS + 8);
        assertEquals(SlotData.EXTRA_DRAWS + 8, slot.extraDraws());
        frame(slot);
        assertEquals((1L + SlotData.EXTRA_DRAWS + 8) * SlotData.DRAW_STEP, slot.draws.bytes);
        slot.wantExtraDraws(1);
        assertEquals(SlotData.EXTRA_DRAWS + 8, slot.extraDraws(), "the room never shrinks");
    }

    @Test
    void addedInstancesLeaveLastFramesPosesInPlace() {
        PackedInstancer<Dot> dots = instancer(0);
        dot(dots, 10);
        SlotData<Memory> slot = slot();
        embeddings.flush(true, light);
        instancers.prepare(true);
        slot.sync(block, instancers, embeddings, light);
        dot(dots, 20);
        embeddings.flush(true, light);
        instancers.prepare(true);
        slot.sync(block, instancers, embeddings, light);
        assertEquals(1, slot.draws.word(7));
        assertEquals(dots.base, slot.draws.word(6), "nothing older was overwritten");
        assertEquals(dots.capacityWords(), instancers.instanceWords());
    }

    @Test
    void aSlotCopiesWhatChangedSinceItsOwnLastTurn() {
        PackedInstancer<Dot> first = instancer(0);
        PackedInstancer<Dot> second = instancer(1);
        Dot one = dot(first, 1);
        dot(first, 2);
        Dot three = dot(second, 3);
        SlotData<Memory> even = slot();
        SlotData<Memory> odd = slot();
        Memory evens = even.instances;
        Memory odds = odd.instances;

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

        SlotData<Memory> late = slot();
        frame(late);
        assertEquals(10, late.instances.word(0), "a slot first used now has all of it");
        assertEquals(30, late.instances.word(second.base));
    }

    @Test
    void aSpanThatMovesIsCopiedAgain() {
        PackedInstancer<Dot> first = instancer(0);
        PackedInstancer<Dot> second = instancer(1);
        dot(first, 1);
        dot(second, 3);
        SlotData<Memory> slot = slot();
        frame(slot);
        int before = second.base;

        for (int i = 0; i < 40; i++) dot(first, 100 + i);
        frame(slot);
        assertEquals(first.capacityWords(), second.base);
        assertTrue(second.base > before, "the first instancer grew past its span");
        assertEquals(3, slot.instances.word(second.base), "unchanged, but it moved");
        assertEquals(139, slot.instances.word(40));
    }

    @Test
    void anInstanceMadeAfterTheFrameWasPreparedWaitsForTheNext() {
        PackedInstancer<Dot> dots = instancer(0);
        dot(dots, 1);
        SlotData<Memory> slot = slot();
        Memory copied = slot.instances;
        embeddings.flush(false, light);
        instancers.prepare(false);
        dot(dots, 2);
        copied.spoil(1);
        slot.sync(block, instancers, embeddings, light);
        assertEquals(1, dots.packedCount());
        assertEquals(STALE, copied.word(1), "not packed yet, so not copied and not drawn");
        frame(slot);
        assertEquals(2, copied.word(1));
    }

    @Test
    void aReplacedBufferIsFilledAgain() {
        PackedInstancer<Dot> first = instancer(0);
        PackedInstancer<Dot> second = instancer(1);
        dot(first, 1);
        dot(second, 3);
        SlotData<Memory> roomy = slot();
        SlotData<Memory> tight = slot(0);
        frame(roomy);
        frame(tight);

        // the last instancer grows in place: no span moves, but the tight slot's buffer is outgrown
        for (int i = 0; i < 40; i++) dot(second, 100 + i);
        roomy.instances.spoil(0);
        frame(roomy);
        frame(tight);
        assertEquals(STALE, roomy.instances.word(0), "room to spare, so the first is left alone");
        assertEquals(1, tight.instances.word(0), "a new buffer holds nothing until it is filled");
        assertEquals(139, tight.instances.word(second.base + 40));
    }

    @Test
    void anInstancerThatStopsDrawingGivesItsSpanUp() {
        PackedInstancer<Dot> first = instancer(0);
        PackedInstancer<Dot> second = instancer(1);
        Dot gone = dot(first, 1);
        dot(second, 3);
        SlotData<Memory> slot = slot();
        frame(slot);

        gone.delete();
        first.compact();
        frame(slot);
        assertEquals(0, second.base);
        assertEquals(3, slot.instances.word(0));
        assertEquals(second.capacityWords(), instancers.instanceWords());
    }

    @Test
    void aUniformTakesOnlyItsOwnType() {
        block.setInt(FlwUniform.TICKS, 7);
        block.setInt(FlwUniform.FOG_SHAPE, 1);
        assertThrows(IllegalArgumentException.class, () -> block.set(FlwUniform.TICKS, 7F));
        assertThrows(IllegalArgumentException.class, () -> block.set(FlwUniform.FOG_RANGE, 1, 2, 3, 4));
        assertThrows(IllegalArgumentException.class, () -> block.set(FlwUniform.DIMENSION, new Matrix4f()));
        assertThrows(IllegalArgumentException.class, () -> block.setInts(FlwUniform.CAMERA_POS, 1, 2, 3, 4));
    }

    @Test
    void uniformsAndEmbeddingsAreCopiedEveryFrame() {
        SlotData<Memory> slot = slot();
        Embedding ship = embeddings.create(Vec3i.ZERO, null, VisualOwner.NONE);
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
    void eachDrawCarriesItsOwnersIds(@TempDir Path shaders) throws IOException {
        VisualOwner beforeTheMap = instancers.owners.entity("create:contraption");
        ids.readEntities(shaders, "entity.53000=create:package\n");
        var model = Fixtures.model(Fixtures.mesh(0, 4));
        var owners = List.of(instancers.owners.entity("create:package"), instancers.owners.entity("create:train"),
                instancers.owners.blockEntity(7), instancers.owners.blockEntity(8), VisualOwner.NONE, beforeTheMap);
        for (int i = 0; i < owners.size(); i++) {
            instancers.instancer(new InstancerKey<>(null, owners.get(i), type, model, i)).createInstance();
        }
        SlotData<Memory> slot = slot();
        frame(slot);
        assertIds(slot, 0, 53000, 0);
        assertIds(slot, 1, 65535, 0);
        assertIds(slot, 2, 0, 42);
        assertIds(slot, 3, 0, 65535);
        assertIds(slot, 4, 0, 0);
        assertIds(slot, 5, 0, 0);
        assertColorwheelIds(slot, 0, 53000, -1);
        assertColorwheelIds(slot, 1, -1, -1);
        assertColorwheelIds(slot, 2, -1, 42);
        assertColorwheelIds(slot, 3, -1, -1);
        assertColorwheelIds(slot, 4, -1, -1);
    }

    /** An id the pack does not list is -1, and so is the one of the other kind of owner. */
    private static void assertColorwheelIds(SlotData<Memory> slot, int draw, int entity, int block) {
        int at = draw * SlotData.DRAW_STEP / Integer.BYTES;
        assertEquals(entity, slot.draws.word(at + 10));
        assertEquals(block, slot.draws.word(at + 11));
    }

    private static void assertIds(SlotData<Memory> slot, int draw, int entity, int block) {
        int at = draw * SlotData.DRAW_STEP / Integer.BYTES;
        assertEquals(entity, slot.draws.word(at + 4));
        assertEquals(block, slot.draws.word(at + 5));
    }

    @Test
    void eachDrawsValuesLieAStepApartInTheListedOrder() {
        for (int bias = 0; bias < 3; bias++) {
            PackedInstancer<Dot> instancer = instancer(bias);
            for (int i = 0; i <= bias; i++) dot(instancer, i);
        }
        SlotData<Memory> slot = slot(0);
        frame(slot);
        List<InstancedDraw> listed = instancers.draws();
        assertEquals(3, listed.size());
        for (int i = 0; i < listed.size(); i++) {
            int at = i * SlotData.DRAW_STEP / Integer.BYTES;
            assertEquals(4 * i, slot.draws.word(at + 1), "draw " + i + " starts at its own mesh's vertices");
            assertEquals(listed.get(i).instancer.base, slot.draws.word(at + 2), "draw " + i + ": its instances");
        }
        assertTrue(listed.get(2).instancer.base > listed.get(1).instancer.base, "each has instances of its own");
    }

    @Test
    void lightIsCopiedAgainWheneverItChanges() {
        SlotData<Memory> slot = slot();
        frame(slot);
        assertEquals(0, slot.lightTable.word(1), "no sections yet: an empty table");
        light.request(new LongOpenHashSet(new long[] {SectionPos.asLong(3, 0, 0)}));
        light.prepare(Fixtures.DARK);
        frame(slot);
        assertEquals(0, slot.lightTable.word(0), "the table's first layer starts at y 0");
        assertEquals(1, slot.lightTable.word(1), "and holds one row");
        light.request(new LongOpenHashSet(new long[] {SectionPos.asLong(3, 5, 0)}));
        light.prepare(Fixtures.DARK);
        frame(slot);
        assertEquals(5, slot.lightTable.word(0), "the section moved up");
    }

    @Test
    void anEmptyEngineStillFillsEveryBufferADrawBinds() {
        SlotData<Memory> slot = slot(0);
        frame(slot);
        // the cull pass sizes its own buffers before it binds them
        for (Memory memory : List.of(slot.uniforms, slot.instances, slot.embeddings, slot.draws, slot.lightTable,
                slot.lightData)) {
            assertTrue(memory.bytes > 0, "a descriptor needs a range");
        }
    }
}
