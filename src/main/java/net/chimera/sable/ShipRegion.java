// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable;

/** On VulkanMod's RenderRegion: the blocks a section is meshed from. */
public interface ShipRegion {
    /** Meshes without shade by direction, which would be baked for the way the ship's blocks are stored. */
    void chimera$onShip();
}
