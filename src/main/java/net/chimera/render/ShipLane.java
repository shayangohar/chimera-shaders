// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.vulkanmod.render.vertex.TerrainRenderType;

/** The pack programs Sable's ships draw with. */
public enum ShipLane {
    TERRAIN, WATER, SHADOW, SHADOW_WATER;

    /** What draws ships' blocks of {@code layer}, in the shadow pass or the view. */
    public static ShipLane of(TerrainRenderType layer, boolean shadow) {
        boolean water = layer == TerrainRenderType.TRANSLUCENT;
        if (shadow) return water ? SHADOW_WATER : SHADOW;
        return water ? WATER : TERRAIN;
    }

    boolean shadow() {
        return this == SHADOW || this == SHADOW_WATER;
    }
}
