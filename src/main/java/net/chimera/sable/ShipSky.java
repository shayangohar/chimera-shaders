// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable;

import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import net.minecraft.core.BlockPos;

/** The sky light of blocks on ships, which are stored under open sky. Loads only where Sable is installed. */
public final class ShipSky {
    private ShipSky() {
    }

    /** {@code light}, packed as the game packs it, with as much sky as reaches the ship {@code pos} is on. */
    public static int reaching(BlockPos pos, int light) {
        ClientSubLevel ship = Sable.HELPER.getContainingClient(pos);
        return ship == null ? light : ship.scaleLightColor(light);
    }
}
