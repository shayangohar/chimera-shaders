// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.vertex;

import net.chimera.render.ChimeraRenderer;

/**
 * Under {@code -Dchimera.alternateTerrainStride}, every other pack load pads terrain vertices to the 36 bytes every
 * pack used before its inputs were sized, so one session compares the two strides.
 */
public final class TerrainStrideAlternation {
    public static final int PADDED_STRIDE = 36;
    private static final boolean ENABLED = ChimeraRenderer.debugFlag("chimera.alternateTerrainStride");
    private static boolean padded;

    private TerrainStrideAlternation() {
    }

    /** Called once as each pack loads. */
    public static void nextLoad() {
        if (ENABLED) padded = !padded;
    }

    static boolean padded() {
        return padded;
    }
}
