// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.chain;

import static org.junit.jupiter.api.Assertions.assertEquals;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

/** A chain instance stands where Create's renderer draws the chain. */
final class ChainSetTest {
    private static final float CLOSE = 1e-4F;

    @Test
    void theChainRunsFromItsStartToItsEnd() {
        BlockPos conveyor = new BlockPos(100, 64, -20);
        BlockPos visual = new BlockPos(4, -2, 7);
        for (Vec3 to : new Vec3[]{new Vec3(9, 0, 0), new Vec3(-3, 4, 6), new Vec3(0, -5, 0.01), new Vec3(2, 0, -7)}) {
            Vec3 start = Vec3.atCenterOf(conveyor).add(0.3, -0.1, 0.4);
            Vec3 end = start.add(to);
            float length = (float) to.length();
            ChainConveyors.Link link = new ChainConveyors.Link(BlockPos.containing(to), start, end, length);
            Matrix4f pose = ChainSet.pose(new Matrix4f(), visual, conveyor, link);
            // the unit chain's axis is local x = z = 0, which renderChain draws around
            assertClose(placed(visual, conveyor, start), pose.transformPosition(new Vector3f()), to + " start");
            assertClose(placed(visual, conveyor, end), pose.transformPosition(new Vector3f(0, length, 0)), to + " end");
        }
    }

    @Test
    void theChainStaysUnscaled() {
        Vec3 start = new Vec3(0.5, 0.5, 0.5);
        ChainConveyors.Link link = new ChainConveyors.Link(new BlockPos(3, 1, 2), start,
                start.add(3, 1, 2), (float) Math.sqrt(14));
        Matrix4f pose = ChainSet.pose(new Matrix4f(), BlockPos.ZERO, BlockPos.ZERO, link);
        Vector3f scale = pose.getScale(new Vector3f());
        assertClose(new Vector3f(1, 1, 1), scale, "a rotation and moves only, so the normal needs no inverse");
    }

    /** A point in the level, against the render origin the visual stands at. */
    private static Vector3f placed(BlockPos visual, BlockPos conveyor, Vec3 point) {
        return new Vector3f((float) (point.x - conveyor.getX() + visual.getX()),
                (float) (point.y - conveyor.getY() + visual.getY()),
                (float) (point.z - conveyor.getZ() + visual.getZ()));
    }

    private static void assertClose(Vector3f expected, Vector3f actual, String what) {
        assertEquals(expected.x, actual.x, CLOSE, what);
        assertEquals(expected.y, actual.y, CLOSE, what);
        assertEquals(expected.z, actual.z, CLOSE, what);
    }
}
