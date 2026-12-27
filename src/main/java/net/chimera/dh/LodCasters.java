// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.interfaces.override.rendering.IDhApiCullingFrustum;
import com.seibel.distanthorizons.api.objects.math.DhApiMat4f;
import com.seibel.distanthorizons.api.objects.math.DhApiVec3i;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.chimera.render.ShadowCullingFrustum;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

/**
 * Stands in for Distant Horizons' own culling in frames whose LODs cast shadows. It keeps what the view or the shadow
 * map needs and remembers which, so that the LODs are culled and sorted once a frame, where Iris has it done twice.
 */
final class LodCasters implements IDhApiCullingFrustum {
    /** Distant Horizons' own; null while this one does not stand in. */
    private IDhApiCullingFrustum view;
    private ShadowCullingFrustum shadow;
    private Vec3 camera;
    private float bottom;
    private float top;
    // by the corner of a section, which no other in use shares
    private final LongOpenHashSet unseen = new LongOpenHashSet();
    private final LongOpenHashSet shadeless = new LongOpenHashSet();

    /**
     * Before Distant Horizons is asked for LODs that cast shadows. Until its own culling is there, or while the player
     * has it off, every section it gives counts as seen and as casting.
     *
     * @param bottom the level's lowest height, and {@code top} its highest
     */
    void begin(ShadowCullingFrustum shadow, Vec3 camera, int bottom, int top) {
        if (view == null) {
            view = DhApi.overrides.get(IDhApiCullingFrustum.class);
            if (view != null) DhApi.overrides.bind(IDhApiCullingFrustum.class, this);
        }
        this.shadow = shadow;
        this.camera = camera;
        this.bottom = (float) (bottom - camera.y);
        this.top = (float) (top - camera.y);
        unseen.clear();
        shadeless.clear();
    }

    /** Leaves the culling to Distant Horizons again. */
    void end() {
        if (view == null) return;
        DhApi.overrides.unbind(IDhApiCullingFrustum.class, this);
        view = null;
        shadow = null;
        unseen.clear();
        shadeless.clear();
    }

    @Override
    public void update(int bottom, int top, DhApiMat4f worldViewProjection) {
        view.update(bottom, top, worldViewProjection);
    }

    @Override
    public boolean intersects(int x, int z, int width, int detail) {
        boolean seen = view.intersects(x, z, width, detail);
        float west = (float) (x - camera.x);
        float north = (float) (z - camera.z);
        boolean casts = shadow.visible(west, bottom, north, west + width, top, north + width);
        if (!seen) unseen.add(ChunkPos.asLong(x, z));
        if (!casts) shadeless.add(ChunkPos.asLong(x, z));
        return seen || casts;
    }

    /** Whether the view shows a section that Distant Horizons gave. */
    boolean seen(DhApiVec3i corner) {
        return !unseen.contains(ChunkPos.asLong(corner.x, corner.z));
    }

    /** Whether it may cast a shadow. */
    boolean casts(DhApiVec3i corner) {
        return !shadeless.contains(ChunkPos.asLong(corner.x, corner.z));
    }

    /** Above any other mod's. */
    @Override
    public int getPriority() {
        return Integer.MAX_VALUE;
    }
}
