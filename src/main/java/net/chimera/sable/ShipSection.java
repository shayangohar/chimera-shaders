// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable;

import java.util.Collection;
import java.util.List;
import java.util.function.Supplier;
import net.chimera.render.vertex.TerrainFaces;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.vulkanmod.render.chunk.RenderSection;
import net.vulkanmod.render.chunk.build.task.BuildTask;
import net.vulkanmod.render.chunk.build.task.CompiledSection;
import net.vulkanmod.render.chunk.build.task.SortTransparencyTask;
import org.joml.Matrix4fc;
import org.joml.Vector3dc;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * A section of a ship, meshed by VulkanMod's chunk builder outside its section grid. Its origin is where the ship's
 * blocks are stored, some 20 million blocks out, so nothing about it may pass through world-space floats.
 */
final class ShipSection extends RenderSection {
    /** A build that fails this often is left alone until the section changes. */
    private static final int ATTEMPTS = 3;
    /** Changes when a build is asked for, which makes an earlier one's result stale. */
    private volatile long revision;
    private boolean dirty = true;
    private BuildTask building;
    private int failures;
    /** The camera where the ship's blocks are stored. */
    private final Supplier<Vector3dc> camera;
    /** Changes when an order is asked for, as {@link #revision} does for a build. */
    private volatile long sorting;
    /** Where the camera was for the last order asked for; null when none was. */
    private Vector3dc sortedFrom;
    private List<BlockEntity> offScreen = List.of();

    ShipSection(Supplier<Vector3dc> camera, int x, int y, int z) {
        super(-1, x, y, z);
        this.camera = camera;
    }

    /** The camera from the section's origin, on any thread. */
    Vector3fc camera() {
        Vector3dc here = camera.get();
        return new Vector3f((float) (here.x() - xOffset), (float) (here.y() - yOffset),
                (float) (here.z() - zOffset));
    }

    /** Whether {@code volume} sees it, its ship standing at {@code placed} around {@code pivot}. */
    boolean seen(ShipCulling.Volume volume, Matrix4fc placed, Vector3dc pivot) {
        return ShipCulling.sees(volume, placed, (float) (xOffset - pivot.x()), (float) (yOffset - pivot.y()),
                (float) (zOffset - pivot.z()));
    }

    /** The groups of its faces that may be turned to the camera (TerrainFaces). */
    int facesInView() {
        Vector3fc here = camera();
        return TerrainFaces.mask((int) Math.floor(here.x()), (int) Math.floor(here.y()), (int) Math.floor(here.z()));
    }

    /** From the camera to the section's middle, squared. */
    double distance() {
        return camera.get().distanceSquared(xOffset + 8.0, yOffset + 8.0, zOffset + 8.0);
    }

    /** Its block entities that render off-screen, such as beacons and winches with their ropes. */
    List<BlockEntity> offScreenBlockEntities() {
        return offScreen;
    }

    /**
     * Keeps the section's own list, and adds to the level's only once Chimera draws. Until then Sable's sections have
     * the same ones there, and taking them out again would lose Sable's.
     */
    @Override
    public void updateGlobalBlockEntities(Collection<BlockEntity> blockEntities) {
        offScreen = List.copyOf(blockEntities);
        if (blockEntities.isEmpty() || Ships.drawing()) super.updateGlobalBlockEntities(blockEntities);
    }

    /** What orders its see-through faces anew, or null while the order still looks right from the camera. */
    SortTransparencyTask sort() {
        CompiledSection compiled = getCompiledSection();
        if (dirty || building != null || !compiled.hasTransparencyState()) return null;
        Vector3dc here = camera.get();
        // an order goes wrong with the angle, so more slowly from far away
        if (sortedFrom != null && here.distanceSquared(sortedFrom) < Math.max(1, distance() / 64)) return null;
        sortedFrom = here;
        return new SortTransparencyTask(this, compiled.getTransparencyState(), revision, ++sorting);
    }

    /** The order asked for was refused. */
    void unsorted() {
        sortedFrom = null;
    }

    /** Whether it needs a build and none is under way. */
    boolean due() {
        return dirty && building == null;
    }

    boolean isBuilding() {
        return building != null;
    }

    /** Opens a build and returns its revision. */
    long begin() {
        dirty = false;
        // a build orders them too
        sortedFrom = camera.get();
        return ++revision;
    }

    void building(BuildTask task) {
        building = task;
    }

    /** The build ended, or never started: {@code again} asks for another. */
    void ended(boolean again) {
        building = null;
        if (again) dirty = true;
    }

    /** Drops whatever is being built and asks for a new build. */
    void restart() {
        BuildTask task = building;
        if (task != null) task.cancel();
        building = null;
        revision++;
        failures = 0;
        dirty = true;
    }

    @Override
    public boolean isDirty() {
        return dirty;
    }

    /** Leaves VulkanMod's section graph alone, which knows no ships. */
    @Override
    public void setDirty(boolean playerChanged) {
        failures = 0;
        dirty = true;
    }

    @Override
    public void setDirtyAfterBuildFailure(long failedRevision) {
        if (failedRevision == revision) ended(++failures < ATTEMPTS);
    }

    @Override
    public long getBuildRevision() {
        return revision;
    }

    @Override
    public long getTransparencyRevision() {
        return sorting;
    }
}
