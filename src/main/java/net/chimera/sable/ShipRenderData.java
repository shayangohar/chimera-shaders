// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable;

import dev.ryanhcode.sable.companion.math.BoundingBox3ic;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import dev.ryanhcode.sable.sublevel.render.SubLevelRenderData;
import dev.ryanhcode.sable.sublevel.render.dispatcher.VanillaSubLevelRenderDispatcher;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.Collection;
import java.util.Set;
import net.minecraft.client.Camera;
import net.minecraft.client.PrioritizeChunkUpdates;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.lwjgl.system.MemoryUtil;

/** A ship's sections as Chimera meshes and draws them, and where the ship stands. */
final class ShipRenderData implements SubLevelRenderData {
    private final ClientSubLevel ship;
    private final Long2ObjectMap<ShipSection> sections = new Long2ObjectOpenHashMap<>();
    private final ShipPlacement placed = new ShipPlacement();
    private final ShipPlacement placedLast = new ShipPlacement();
    private long placedIn = -1;
    private float blockLight;
    /** The camera where the ship's blocks are stored; builders read it. */
    private volatile Vector3dc camera = new Vector3d();

    ShipRenderData(ClientSubLevel ship) {
        this.ship = ship;
        Ships.LIVE.add(this);
        resize();
    }

    Collection<ShipSection> sections() {
        return sections.values();
    }

    /** Whether any of the ship can be drawn yet. */
    boolean shown() {
        for (ShipSection section : sections.values()) {
            if (section.isCompiled()) return true;
        }
        return false;
    }

    /** Whether every section is built, or will not be. */
    boolean settled() {
        for (ShipSection section : sections.values()) {
            if (section.isDirty() || section.isBuilding()) return false;
        }
        return true;
    }

    /** Takes up the ship's bounds, keeping the sections it still has. */
    void resize() {
        BoundingBox3ic bounds = ship.getPlot().getBoundingBox();
        boolean none = bounds == null || bounds.volume() <= 0;
        sections.values().removeIf(section -> {
            if (!none && within(bounds, section.xOffset >> 4, section.yOffset >> 4, section.zOffset >> 4)) return false;
            Ships.BUILDS.release(section);
            return true;
        });
        if (none) return;
        for (int x = bounds.minX() >> 4; x <= bounds.maxX() >> 4; x++) {
            for (int y = bounds.minY() >> 4; y <= bounds.maxY() >> 4; y++) {
                for (int z = bounds.minZ() >> 4; z <= bounds.maxZ() >> 4; z++) {
                    long key = SectionPos.asLong(x, y, z);
                    if (sections.containsKey(key)) continue;
                    ShipSection section = new ShipSection(() -> camera, x << 4, y << 4, z << 4);
                    section.setChunkArea(Ships.BUILDS.pool());
                    sections.put(key, section);
                }
            }
        }
    }

    private static boolean within(BoundingBox3ic bounds, int x, int y, int z) {
        return x >= bounds.minX() >> 4 && x <= bounds.maxX() >> 4 && y >= bounds.minY() >> 4
                && y <= bounds.maxY() >> 4 && z >= bounds.minZ() >> 4 && z <= bounds.maxZ() >> 4;
    }

    /** Tells the sections where the camera is as the ship sees it. */
    void aim(Vector3dc world) {
        camera = ship.renderPose().transformPositionInverse(new Vector3d(world));
    }

    /** Takes up where the ship stands in {@code frame}, keeping the frame before. */
    void place(long frame) {
        if (placedIn == frame) return;
        Pose3dc pose = ship.renderPose();
        placedLast.set(placed);
        placed.set(pose.position(), pose.orientation(), pose.scale(), pose.rotationPoint());
        // a ship not drawn last frame has moved from nowhere
        if (placedIn != frame - 1) placedLast.set(placed);
        placedIn = frame;
        blockLight = VanillaSubLevelRenderDispatcher.isSingleBlock(ship) ? 16.0F * worldBlockLight(pose) : 0.0F;
    }

    /** A ship of one block takes the block light of where it is, as Sable gives it; a larger one has its own. */
    private int worldBlockLight(Pose3dc pose) {
        Vector3dc at = pose.position();
        return ship.getLevel().getBrightness(LightLayer.BLOCK, BlockPos.containing(at.x(), at.y(), at.z()));
    }

    /** Writes a section's record for ShipTerrainStage at {@code address}, seen from {@code camera}. */
    void write(ShipSection section, Vector3dc camera, long address) {
        placed.write(section.xOffset, section.yOffset, section.zOffset, camera, address);
        placedLast.write(section.xOffset, section.yOffset, section.zOffset, camera, address + 48);
        MemoryUtil.memPutFloat(address + 96, ship.getLatestSkyLightScale() / 15.0F);
        MemoryUtil.memPutFloat(address + 100, blockLight);
        MemoryUtil.memSet(address + 104, 0, 8);
    }

    @Override
    public ClientSubLevel getSubLevel() {
        return ship;
    }

    @Override
    public void rebuild() {
        sections.values().forEach(section -> {
            // the level may have dropped them, and a build adds only those the section does not count as added
            section.updateGlobalBlockEntities(Set.of());
            section.setDirty(true);
        });
    }

    @Override
    public void setDirty(int x, int y, int z, boolean playerChanged) {
        ShipSection section = sections.get(SectionPos.asLong(x, y, z));
        if (section != null) section.setDirty(playerChanged);
    }

    @Override
    public boolean isSectionCompiled(int x, int y, int z) {
        ShipSection section = sections.get(SectionPos.asLong(x, y, z));
        return section == null || section.isCompiled();
    }

    @Override
    public void compileSections(PrioritizeChunkUpdates updates, RenderRegionCache regions, Camera camera) {
        Ships.build(this, camera);
    }

    @Override
    public int getVisibleSectionCount() {
        return sections.size();
    }

    @Override
    public void close() {
        sections.values().forEach(Ships.BUILDS::release);
        sections.clear();
        Ships.LIVE.remove(this);
    }
}
