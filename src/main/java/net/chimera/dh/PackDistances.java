// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import com.seibel.distanthorizons.api.DhApi;
import net.chimera.render.PackLodInputs;

/** Distant Horizons' distances for shader packs, asked for as Iris does (DHCompatInternal). */
final class PackDistances implements PackLodInputs.Distances {
    /** Follows how fast the player moves and how high up they are, so it can change each frame. */
    @Override
    public float nearPlane() {
        // the moment in the tick, which Distant Horizons ignores
        return DhApi.Delayed.renderProxy.getNearClipPlaneDistanceInBlocks(0);
    }

    @Override
    public int renderDistance() {
        return DhApi.Delayed.configs.graphics().chunkRenderDistance().getValue() * 16;
    }
}
