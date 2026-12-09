// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.vertex;

import net.minecraft.world.phys.Vec3;

import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Last frame's family vertices of each entity, block entity and particle, for DLSS's motion. A vertex is known by
 * its owner and its place in the owner's vertex order, and must keep its UV; anything else reads as still in the
 * world. An owner whose vertex count changed between its last two frames, such as a growing trail, matches nothing,
 * since its order may have shifted; the frame of a change still matches, as its count is only known after it.
 * Positions are camera-relative, as the host writes them.
 */
public final class ObjectMotionHistory {
    private static final ObjectMotionHistory SHARED = new ObjectMotionHistory();
    private static final int FLOATS = 5;
    /** Half float's largest finite value. */
    private static final float HALF_MAX = 65504.0F;
    /** The map is made afresh once it holds less than a quarter of its peak. */
    private static final int SHRINK_BELOW = 4;

    private Map<Object, Track> tracks = new IdentityHashMap<>();
    /** The most owners the map has held since it was made; its table never shrinks. */
    private int peak;
    private Object lastOwner;
    private Track lastTrack;
    private Vec3 camera;
    private float cameraMoveX;
    private float cameraMoveY;
    private float cameraMoveZ;

    /** One owner's vertices: x, y, z, u, v each, this frame and last; a particle's quad fits at first. */
    static final class Track {
        private float[] current = new float[FLOATS * 4];
        private float[] previous = new float[FLOATS * 4];
        private int previousCount;
        private int next;
        /** Whether last frame drew as many vertices as the frame before. */
        private boolean steady;

        /** This frame's next vertex; unknown until {@link #record} fills it. */
        int nextOrdinal() {
            int ordinal = next++;
            if ((ordinal + 1) * FLOATS > current.length) {
                float[] grown = new float[Math.max(current.length * 2, (ordinal + 1) * FLOATS)];
                System.arraycopy(current, 0, grown, 0, current.length);
                current = grown;
            }
            current[ordinal * FLOATS + 3] = Float.NaN;
            return ordinal;
        }
    }

    public static ObjectMotionHistory shared() {
        return SHARED;
    }

    /** Starts a world frame at {@code camera}: this frame's vertices become last frame's, and unseen owners go. */
    public void beginFrame(Vec3 camera) {
        Vec3 previous = this.camera == null ? camera : this.camera;
        this.camera = camera;
        cameraMoveX = (float) (previous.x - camera.x);
        cameraMoveY = (float) (previous.y - camera.y);
        cameraMoveZ = (float) (previous.z - camera.z);
        lastOwner = null;
        lastTrack = null;
        peak = Math.max(peak, tracks.size());
        for (Iterator<Track> each = tracks.values().iterator(); each.hasNext(); ) {
            Track track = each.next();
            if (track.next == 0) {
                each.remove();
                continue;
            }
            // a new owner has no frame before
            track.steady = track.previousCount == 0 || track.next == track.previousCount;
            float[] swapped = track.previous;
            track.previous = track.current;
            track.previousCount = track.next;
            track.current = swapped;
            track.next = 0;
        }
        // after a burst of particles, a smaller map, so later frames don't walk the burst's table
        if (tracks.size() * SHRINK_BELOW < peak) {
            tracks = new IdentityHashMap<>(tracks);
            peak = tracks.size();
        }
    }

    /** Forgets every owner, as after a pack load or a frame the pack didn't draw. */
    public void clear() {
        tracks = new IdentityHashMap<>();
        peak = 0;
        lastOwner = null;
        lastTrack = null;
    }

    /** The most owners the map has held since it was last made, for tests. */
    int peak() {
        return peak;
    }

    /** {@code owner}'s track, or null outside an entity or block entity. */
    Track track(Object owner) {
        if (owner == null) return null;
        if (owner != lastOwner) {
            lastOwner = owner;
            lastTrack = tracks.computeIfAbsent(owner, unused -> new Track());
        }
        return lastTrack;
    }

    /**
     * Records a vertex of {@code track} at {@code ordinal} and writes its move since last frame in the world into
     * {@code moved}: zero without a match.
     */
    void move(Track track, int ordinal, float x, float y, float z, float u, float v, float[] moved) {
        moved[0] = 0.0F;
        moved[1] = 0.0F;
        moved[2] = 0.0F;
        // an ordinal from before beginFrame is no longer this track's
        if (track == null || ordinal < 0 || ordinal >= track.next) return;
        int at = ordinal * FLOATS;
        float[] current = track.current;
        current[at] = x;
        current[at + 1] = y;
        current[at + 2] = z;
        current[at + 3] = u;
        current[at + 4] = v;
        if (!track.steady || ordinal >= track.previousCount) return;
        float[] previous = track.previous;
        if (previous[at + 3] != u || previous[at + 4] != v) return;
        moved[0] = half(previous[at] - x + cameraMoveX);
        moved[1] = half(previous[at + 1] - y + cameraMoveY);
        moved[2] = half(previous[at + 2] - z + cameraMoveZ);
    }

    /** Clamped to stay finite as a half float; NaN, from a pose that wasn't finite, reads as still. */
    private static float half(float value) {
        return Float.isNaN(value) ? 0.0F : Math.max(-HALF_MAX, Math.min(HALF_MAX, value));
    }

    /** Owners held, for tests. */
    int owners() {
        return tracks.size();
    }
}
