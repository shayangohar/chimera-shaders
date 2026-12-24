// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.api.sublevel.ClientSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.ChunkPos;

/** A level's light, with Sable's ships in scenes of their own. Loads only where Sable is installed. */
final class ShipLight implements LightSections.Source {
    /** The scene of a ship that has just gone, whose sections are still wanted for a frame. */
    private static final int GONE = Integer.MAX_VALUE;
    private final ClientLevel level;
    private final LightSections.Source light;

    private ShipLight(ClientLevel level) {
        this.level = level;
        this.light = LightSections.of(level);
    }

    static LightSections.Source of(ClientLevel level) {
        return new ShipLight(level);
    }

    @Override
    public int at(int x, int y, int z) {
        return light.at(x, y, z);
    }

    /** Numbered as Sable numbers them for {@link ShipEmbedding}, and counted from the chunk it counts from there. */
    @Override
    public LightSections.Scene scene(int x, int z) {
        ClientSubLevelContainer container = SubLevelContainer.getContainer(level);
        if (container == null || !container.inBounds(x, z)) return null;
        // never the level's, whose table would then span the way out to them
        if (!(Sable.HELPER.getContaining(level, x, z) instanceof ClientSubLevel ship)) {
            return new LightSections.Scene(GONE, x, z);
        }
        ChunkPos centre = ship.getPlot().getCenterChunk();
        return new LightSections.Scene(container.getLightingSceneId(ship), centre.x, centre.z);
    }
}
