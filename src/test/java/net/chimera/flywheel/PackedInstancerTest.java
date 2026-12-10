// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import net.chimera.flywheel.Fixtures.Dot;
import net.chimera.flywheel.Fixtures.DotType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

/** An instancer keeps its packed data in step with the instances mods add, change, hide and remove. */
final class PackedInstancerTest {
    private final Instancers owner = new Instancers();
    private final DotType type = new DotType(4);
    private final PackedInstancer<Dot> dots = instancer(type, 0);
    private long frame;

    @AfterEach
    void free() {
        owner.delete();
    }

    private PackedInstancer<Dot> instancer(DotType type, int bias) {
        return owner.instancer(Fixtures.key(type, Fixtures.model(Fixtures.mesh(0, 3)), bias));
    }

    private Dot dot(PackedInstancer<Dot> instancer, int value) {
        Dot dot = instancer.createInstance();
        dot.value = value;
        return dot;
    }

    /** The packed values after another frame. */
    private int[] packed(PackedInstancer<Dot> instancer) {
        instancer.compact();
        instancer.pack(++frame);
        int[] values = new int[instancer.instanceCount()];
        for (int i = 0; i < values.length; i++) {
            values[i] = MemoryUtil.memGetInt(instancer.data() + (long) i * instancer.stride);
        }
        return values;
    }

    @Test
    void onlyChangedInstancesAreRepacked() {
        dot(dots, 1);
        Dot second = dot(dots, 2);
        dot(dots, 3);
        assertEquals("[1, 2, 3]", Arrays.toString(packed(dots)));
        assertEquals(1, dots.packedAt());

        second.value = 9;
        assertEquals("[1, 2, 3]", Arrays.toString(packed(dots)), "nobody said it changed");
        assertEquals(1, dots.packedAt(), "nothing was packed in the second frame");

        second.setChanged();
        assertEquals("[1, 9, 3]", Arrays.toString(packed(dots)));
        assertEquals(3, dots.packedAt());
    }

    @Test
    void removingAnInstanceClosesItsGap() {
        dot(dots, 1);
        Dot second = dot(dots, 2);
        dot(dots, 3);
        Dot fourth = dot(dots, 4);
        packed(dots);

        second.delete();
        assertEquals("[1, 3, 4]", Arrays.toString(packed(dots)));
        fourth.value = 40;
        fourth.setChanged();
        assertEquals("[1, 3, 40]", Arrays.toString(packed(dots)), "its handle followed it down");
        second.setChanged();
        assertEquals("[1, 3, 40]", Arrays.toString(packed(dots)), "a deleted instance changes nothing");
    }

    @Test
    void theDrawnCountFollowsRemovalsThatRepackNothing() {
        dot(dots, 1);
        Dot last = dot(dots, 2);
        packed(dots);
        assertEquals(2, dots.packedCount());
        last.delete();
        assertEquals(2, dots.packedCount(), "until the next frame packs");
        long before = dots.packedAt();
        packed(dots);
        assertEquals(1, dots.packedCount());
        assertEquals(before, dots.packedAt(), "the survivor's data did not change");
    }

    @Test
    void aHiddenInstanceLeavesAndComesBack() {
        dot(dots, 1);
        Dot second = dot(dots, 2);
        packed(dots);

        second.setVisible(false);
        assertFalse(second.handle().isVisible());
        assertEquals("[1]", Arrays.toString(packed(dots)));
        second.value = 7;
        second.setChanged();
        assertEquals("[1]", Arrays.toString(packed(dots)), "hidden, so not packed");

        second.setVisible(true);
        assertTrue(second.handle().isVisible());
        assertEquals("[1, 7]", Arrays.toString(packed(dots)));

        second.setVisible(false);
        second.setVisible(true);
        assertEquals("[1, 7]", Arrays.toString(packed(dots)), "hidden and shown within a frame, it is there once");
    }

    @Test
    void aStolenInstanceMovesToItsNewInstancer() {
        PackedInstancer<Dot> other = instancer(type, 1);
        dot(dots, 1);
        Dot moving = dot(dots, 2);
        dot(other, 5);
        packed(dots);

        other.stealInstance(moving);
        assertEquals("[1]", Arrays.toString(packed(dots)));
        assertEquals("[5, 2]", Arrays.toString(packed(other)));
        moving.value = 6;
        moving.setChanged();
        assertEquals("[5, 6]", Arrays.toString(packed(other)));
        other.stealInstance(moving);
        assertEquals(2, other.instanceCount(), "already there");
    }

    @Test
    void anInstancerEmptiedByAThiefLeavesTheStolenHandleAlive() {
        PackedInstancer<Dot> other = instancer(type, 1);
        Dot only = dot(dots, 1);
        packed(dots);

        other.stealInstance(only);
        assertEquals("[]", Arrays.toString(packed(dots)));
        only.value = 8;
        only.setChanged();
        assertEquals("[8]", Arrays.toString(packed(other)), "the handle is the thief's now");
        only.delete();
        assertEquals("[]", Arrays.toString(packed(other)));
    }

    @Test
    void aHiddenInstanceCanBeStolenAndReappearsInTheThief() {
        PackedInstancer<Dot> other = instancer(type, 1);
        Dot hidden = dot(dots, 3);
        hidden.setVisible(false);
        other.stealInstance(hidden);
        hidden.setVisible(true);
        assertEquals("[]", Arrays.toString(packed(dots)));
        assertEquals("[3]", Arrays.toString(packed(other)));
    }

    @Test
    void clearingLeavesDeadHandles() {
        Dot dot = dot(dots, 1);
        packed(dots);
        dots.clear();
        assertEquals(0, dots.instanceCount());
        assertFalse(dot.handle().isVisible());
        dot.setChanged();
        dot.setVisible(true);
        dot.delete();
        assertEquals(0, dots.instanceCount(), "a dead handle does nothing");
    }

    @Test
    void growingKeepsEveryInstance() {
        for (int i = 0; i < 100; i++) dot(dots, i);
        int[] values = packed(dots);
        assertEquals(100, values.length);
        for (int i = 0; i < 100; i++) assertEquals(i, values[i]);
        dot(dots, 100);
        assertEquals(100, packed(dots)[100]);
    }

    @Test
    void anInstanceTakesWholeUints() {
        PackedInstancer<Dot> odd = instancer(new DotType(6), 0);
        assertEquals(8, odd.stride);
        dot(odd, 1);
        dot(odd, 2);
        assertEquals("[1, 2]", Arrays.toString(packed(odd)));
        assertEquals(0, MemoryUtil.memGetInt(odd.data() + 4), "the bytes past the layout are zero");
    }
}
