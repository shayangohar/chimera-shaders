// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.vertex;

import net.chimera.render.shader.ChimeraEntityBridge;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/** Moves are last frame's world position minus this frame's; positions are given camera-relative. */
final class ObjectMotionHistoryTest {
    private static final float[] STILL = new float[3];
    private final ObjectMotionHistory history = new ObjectMotionHistory();
    private final Object owner = new Object();

    @Test
    void aVertexMovesByItsStepInTheWorld() {
        history.beginFrame(new Vec3(0, 0, 0));
        assertArrayEquals(STILL, vertex(1, 2, 3), "no last frame");
        history.beginFrame(new Vec3(1, 0, 0));
        // world x 1 to 1.5, while the camera moved 1
        assertArrayEquals(new float[] {-0.5F, 0, 0}, vertex(0.5F, 2, 3));
    }

    @Test
    void aVertexStillInTheWorldHasNoMoveWhileTheCameraMoves() {
        history.beginFrame(new Vec3(100.25, 64, -30));
        vertex(1, 2, 3);
        history.beginFrame(new Vec3(100.75, 63.5, -29));
        assertArrayEquals(new float[] {0, 0, 0}, vertex(0.5F, 2.5F, 2));
    }

    @Test
    void aVertexIsKnownByItsOrderAndUv() {
        history.beginFrame(Vec3.ZERO);
        ObjectMotionHistory.Track track = history.track(owner);
        move(track, track.nextOrdinal(), 0, 0, 0, 0.25F, 0.5F);
        move(track, track.nextOrdinal(), 1, 0, 0, 0.75F, 0.5F);
        history.beginFrame(Vec3.ZERO);
        track = history.track(owner);
        assertArrayEquals(new float[] {-1, 0, 0}, move(track, track.nextOrdinal(), 1, 0, 0, 0.25F, 0.5F));
        assertArrayEquals(STILL, move(track, track.nextOrdinal(), 2, 0, 0, 0.5F, 0.5F), "another UV");
        assertArrayEquals(STILL, move(track, track.nextOrdinal(), 3, 0, 0, 0.75F, 0.5F), "a vertex more");
    }

    @Test
    void aVertexWithAnotherVIsUnknown() {
        history.beginFrame(Vec3.ZERO);
        ObjectMotionHistory.Track track = history.track(owner);
        move(track, track.nextOrdinal(), 0, 0, 0, 0.25F, 0.5F);
        history.beginFrame(Vec3.ZERO);
        track = history.track(owner);
        assertArrayEquals(STILL, move(track, track.nextOrdinal(), 1, 0, 0, 0.25F, 0.75F));
    }

    /** The swapped array still holds a vertex from three frames back, with the same UV. */
    @Test
    void aVertexPastLastFramesCountIsUnknown() {
        int[] counts = {2, 1, 1};
        for (int count : counts) {
            history.beginFrame(Vec3.ZERO);
            for (int vertex = 0; vertex < count; vertex++) vertex(vertex * 5, 0, 0);
        }
        history.beginFrame(Vec3.ZERO);
        assertArrayEquals(STILL, vertex(0, 0, 0));
        assertArrayEquals(STILL, vertex(9, 0, 0));
    }

    /** A trail that grows each frame shifts its order, so a match would pair neighbours. */
    @Test
    void anOwnerWhoseCountChangedMatchesNothingUntilItSettles() {
        int[] counts = {1, 2, 1, 1};
        for (int count : counts) {
            history.beginFrame(Vec3.ZERO);
            for (int vertex = 0; vertex < count; vertex++) vertex(vertex * 5, 0, 0);
        }
        history.beginFrame(Vec3.ZERO);
        assertArrayEquals(new float[] {-1, 0, 0}, vertex(1, 0, 0), "steady again");
        for (int count : new int[] {2, 1}) {
            history.beginFrame(Vec3.ZERO);
            for (int vertex = 0; vertex < count; vertex++) vertex(vertex * 5, 0, 0);
        }
        history.beginFrame(Vec3.ZERO);
        assertArrayEquals(STILL, vertex(1, 0, 0), "two frames ago it drew two");
    }

    /** The slot it would have filled holds two frames ago, with the same UV. */
    @Test
    void aVertexStartedButNeverFilledIsUnknownNextFrame() {
        for (int frame = 0; frame < 2; frame++) {
            history.beginFrame(Vec3.ZERO);
            ObjectMotionHistory.Track track = history.track(owner);
            move(track, track.nextOrdinal(), 0, 0, 0, 0, 0);
            move(track, track.nextOrdinal(), 5, 0, 0, 1, 0);
        }
        history.beginFrame(Vec3.ZERO);
        ObjectMotionHistory.Track track = history.track(owner);
        move(track, track.nextOrdinal(), 0, 0, 0, 0, 0);
        track.nextOrdinal();
        history.beginFrame(Vec3.ZERO);
        track = history.track(owner);
        assertArrayEquals(STILL, move(track, track.nextOrdinal(), 0, 0, 0, 0, 0));
        assertArrayEquals(STILL, move(track, track.nextOrdinal(), 1, 0, 0, 1, 0));
    }

    @Test
    void anOwnerNotDrawnForAFrameIsForgotten() {
        history.beginFrame(Vec3.ZERO);
        vertex(0, 0, 0);
        history.beginFrame(Vec3.ZERO);
        history.track(new Object());
        assertEquals(2, history.owners(), "an owner that drew no vertex stays to the frame's end");
        history.beginFrame(Vec3.ZERO);
        assertEquals(0, history.owners());
        assertArrayEquals(STILL, vertex(1, 0, 0));
    }

    @Test
    void aVertexStartedBeforeTheFrameIsDropped() {
        history.beginFrame(Vec3.ZERO);
        ObjectMotionHistory.Track track = history.track(owner);
        int ordinal = 0;
        for (int vertex = 0; vertex < 100; vertex++) ordinal = track.nextOrdinal();
        history.beginFrame(Vec3.ZERO);
        assertArrayEquals(STILL, move(track, ordinal, 0, 0, 0, 0, 0));
    }

    @Test
    void anOwnerBackAfterAFrameAwayIsFollowedAgain() {
        history.beginFrame(Vec3.ZERO);
        vertex(0, 0, 0);
        history.beginFrame(Vec3.ZERO);
        history.beginFrame(Vec3.ZERO);
        vertex(1, 0, 0);
        history.beginFrame(Vec3.ZERO);
        assertArrayEquals(new float[] {-2, 0, 0}, vertex(3, 0, 0));
    }

    @Test
    void installingLanesForgetsTheOwners() {
        ObjectMotionHistory shared = ObjectMotionHistory.shared();
        shared.beginFrame(Vec3.ZERO);
        shared.track(owner).nextOrdinal();
        ChimeraEntityBridge.install(null);
        assertEquals(0, shared.owners());
    }

    @Test
    void clearForgetsTheOwners() {
        history.beginFrame(Vec3.ZERO);
        vertex(0, 0, 0);
        history.clear();
        assertEquals(0, history.owners());
        history.beginFrame(Vec3.ZERO);
        assertArrayEquals(STILL, vertex(1, 0, 0));
    }

    /** A burst of particles leaves a map made afresh, still holding the owners that stay. */
    @Test
    void theMapShrinksAfterABurst() {
        history.beginFrame(Vec3.ZERO);
        vertex(0, 0, 0);
        for (int particle = 0; particle < 100; particle++) {
            ObjectMotionHistory.Track track = history.track(new Object());
            move(track, track.nextOrdinal(), 0, 0, 0, 0, 0);
        }
        history.beginFrame(Vec3.ZERO);
        assertEquals(101, history.peak());
        vertex(1, 0, 0);
        history.beginFrame(Vec3.ZERO);
        assertEquals(1, history.owners());
        assertEquals(1, history.peak(), "made afresh");
        assertArrayEquals(new float[] {-1, 0, 0}, vertex(2, 0, 0), "the owner that stayed keeps its history");
    }

    @Test
    void movesStayFiniteAsHalfFloats() {
        history.beginFrame(Vec3.ZERO);
        vertex(1.0e6F, -1.0e6F, 0);
        history.beginFrame(Vec3.ZERO);
        assertArrayEquals(new float[] {65504, -65504, 0}, vertex(0, 0, 0));
    }

    @Test
    void aNanPoseReadsAsStill() {
        history.beginFrame(Vec3.ZERO);
        vertex(Float.NaN, Float.NaN, Float.NaN);
        history.beginFrame(Vec3.ZERO);
        assertArrayEquals(STILL, vertex(0, 0, 0));
    }

    @Test
    void eachOwnerHasItsTrack() {
        history.beginFrame(Vec3.ZERO);
        Object other = new Object();
        ObjectMotionHistory.Track first = history.track(owner);
        assertNotSame(first, history.track(other));
        assertSame(first, history.track(owner));
        assertNull(history.track(null), "nothing outside an entity or block entity");
        assertArrayEquals(STILL, move(null, -1, 1, 2, 3, 0, 0));
    }

    private float[] vertex(float x, float y, float z) {
        ObjectMotionHistory.Track track = history.track(owner);
        return move(track, track.nextOrdinal(), x, y, z, 0.5F, 0.5F);
    }

    private float[] move(ObjectMotionHistory.Track track, int ordinal, float x, float y, float z, float u, float v) {
        float[] moved = {Float.NaN, Float.NaN, Float.NaN};
        history.move(track, ordinal, x, y, z, u, v, moved);
        return moved;
    }
}
