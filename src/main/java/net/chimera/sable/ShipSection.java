// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable;

import net.vulkanmod.render.chunk.ChunkArea;
import net.vulkanmod.render.chunk.RenderSection;
import net.vulkanmod.render.chunk.build.task.BuildTask;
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
    private volatile boolean dirty = true;
    private volatile BuildTask building;
    private volatile int failures;
    /** The camera from the section's origin, in the ship's space; builders read it. */
    private volatile Vector3fc camera = new Vector3f();

    ShipSection(int x, int y, int z, ChunkArea area) {
        super(-1, x, y, z);
        setChunkArea(area);
    }

    /** @param here the camera where the ship's blocks are stored */
    void aim(Vector3dc here) {
        camera = new Vector3f((float) (here.x() - xOffset), (float) (here.y() - yOffset),
                (float) (here.z() - zOffset));
    }

    Vector3fc camera() {
        return camera;
    }

    /** From the camera to the section's middle, squared. */
    float distance() {
        return camera.distanceSquared(8, 8, 8);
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
        return revision;
    }
}
