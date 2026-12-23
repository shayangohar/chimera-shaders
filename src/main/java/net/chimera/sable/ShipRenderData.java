// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable;

import dev.ryanhcode.sable.companion.math.BoundingBox3ic;
import dev.ryanhcode.sable.companion.math.Pose3d;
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
import net.vulkanmod.render.vertex.VertexBuilder;
import org.joml.Matrix3d;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.lwjgl.system.MemoryUtil;

/** A ship's sections as Chimera meshes and draws them, and where the ship stands. */
final class ShipRenderData implements SubLevelRenderData {
    /** What VulkanMod's compressed vertices leave out of every position. */
    private static final double BIAS = -VertexBuilder.CompressedVertexBuilder.POS_OFFSET;
    private final ClientSubLevel ship;
    private final Long2ObjectMap<ShipSection> sections = new Long2ObjectOpenHashMap<>();
    private final Pose3d pose = new Pose3d();
    private final Pose3d lastPose = new Pose3d();
    private long posedIn = -1;
    private float blockLight;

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
                    if (!sections.containsKey(key)) {
                        sections.put(key, new ShipSection(x << 4, y << 4, z << 4, Ships.BUILDS.pool()));
                    }
                }
            }
        }
    }

    private static boolean within(BoundingBox3ic bounds, int x, int y, int z) {
        return x >= bounds.minX() >> 4 && x <= bounds.maxX() >> 4 && y >= bounds.minY() >> 4
                && y <= bounds.maxY() >> 4 && z >= bounds.minZ() >> 4 && z <= bounds.maxZ() >> 4;
    }

    /** Tells the sections where the camera is as the ship sees it. */
    void aim(Vector3dc camera) {
        Vector3d here = ship.renderPose().transformPositionInverse(new Vector3d(camera));
        for (ShipSection section : sections.values()) section.aim(here);
    }

    /** Takes up the ship's pose for {@code frame}, keeping the one before. */
    void pose(long frame) {
        if (posedIn == frame) return;
        Pose3dc now = ship.renderPose();
        // a ship not drawn last frame has moved from nowhere
        lastPose.set(posedIn == frame - 1 ? pose : now);
        pose.set(now);
        posedIn = frame;
        blockLight = VanillaSubLevelRenderDispatcher.isSingleBlock(ship) ? 16.0F * worldBlockLight() : 0.0F;
    }

    /** A ship of one block takes the block light of where it is, as Sable gives it; a larger one has its own. */
    private int worldBlockLight() {
        Vector3dc at = pose.position();
        return ship.getLevel().getBrightness(LightLayer.BLOCK, BlockPos.containing(at.x(), at.y(), at.z()));
    }

    /** Writes a section's record for ShipTerrainStage at {@code address}, seen from {@code camera}. */
    void write(ShipSection section, Vector3dc camera, long address) {
        rows(pose, section, camera, address);
        rows(lastPose, section, camera, address + 48);
        MemoryUtil.memPutFloat(address + 96, ship.getLatestSkyLightScale() / 15.0F);
        MemoryUtil.memPutFloat(address + 100, blockLight);
        MemoryUtil.memSet(address + 104, 0, 8);
    }

    /** In doubles until it is near the camera: a ship's blocks are stored where a float steps by two blocks. */
    private static void rows(Pose3dc pose, ShipSection section, Vector3dc camera, long address) {
        Vector3dc pivot = pose.rotationPoint();
        Matrix3d turn = new Matrix3d().rotation(pose.orientation()).scale(pose.scale());
        Vector3d origin = turn.transform(new Vector3d(section.xOffset + BIAS - pivot.x(),
                section.yOffset + BIAS - pivot.y(), section.zOffset + BIAS - pivot.z()))
                .add(pose.position()).sub(camera);
        row(address, turn.m00, turn.m10, turn.m20, origin.x);
        row(address + 16, turn.m01, turn.m11, turn.m21, origin.y);
        row(address + 32, turn.m02, turn.m12, turn.m22, origin.z);
    }

    private static void row(long address, double x, double y, double z, double offset) {
        MemoryUtil.memPutFloat(address, (float) x);
        MemoryUtil.memPutFloat(address + 4, (float) y);
        MemoryUtil.memPutFloat(address + 8, (float) z);
        MemoryUtil.memPutFloat(address + 12, (float) offset);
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
