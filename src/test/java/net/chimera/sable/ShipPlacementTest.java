// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import net.vulkanmod.render.vertex.VertexBuilder;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/** A ship's blocks land where its pose puts them, though they are stored 20 million blocks out. */
final class ShipPlacementTest {
    private static final Vector3dc PIVOT = new Vector3d(20_480_013.5, 97.25, 20_480_006.75);
    private static final Vector3dc CAMERA = new Vector3d(98.4, 71.6, -29.3);

    @Test
    void aTurnedShipStandsToAHairsBreadth() {
        Vector3dc position = new Vector3d(100.125, 70.5, -30.0625);
        Quaterniond orientation = new Quaterniond().rotateXYZ(0.3, 1.1, -0.7);
        Vector3dc scale = new Vector3d(0.5, 2.0, 1.25);
        ShipPlacement placement = new ShipPlacement();
        placement.set(position, orientation, scale, PIVOT);
        for (Vector3dc corner : new Vector3dc[] {new Vector3d(), new Vector3d(16.0), new Vector3d(3.5, 0.0625, 9.0)}) {
            Vector3d stored = new Vector3d(20_480_000.0, 96.0, 20_480_000.0).add(corner);
            Vector3d expected = orientation.transform(stored.sub(PIVOT).mul(scale)).add(position).sub(CAMERA);
            assertClose(expected, seen(placement, corner));
        }
    }

    /** PlainShips turns the camera into the ship's axes instead. */
    @Test
    void aShipOutsideTheLevelStandsTheSame() {
        Vector3dc position = new Vector3d(100.125, 70.5, -30.0625);
        Quaterniond orientation = new Quaterniond().rotateXYZ(0.3, 1.1, -0.7);
        Vector3d scale = new Vector3d(0.5, 2.0, 1.25);
        ShipPlacement placement = new ShipPlacement();
        placement.set(position, orientation, scale, PIVOT);
        Vector3d camera = orientation.transformInverse(new Vector3d(CAMERA).sub(position)).div(scale).add(PIVOT);
        Vector3f offset = ShipPlacement.offset(20_480_000, 96, 20_480_000, camera);
        Vector3d corner = new Vector3d(3.5, 0.0625, 9.0);
        Vector3d along = new Vector3d(corner).add(new Vector3d(VertexBuilder.CompressedVertexBuilder.POS_OFFSET))
                .add(offset.x, offset.y, offset.z);
        assertClose(seen(placement, corner), orientation.transform(along.mul(scale)));
    }

    @Test
    void aCopyKeepsWhereItStood() {
        ShipPlacement now = new ShipPlacement();
        now.set(new Vector3d(1.0, 2.0, 3.0), new Quaterniond().rotateY(0.4), new Vector3d(1.5), PIVOT);
        Vector3d corner = new Vector3d(9.0, 1.0, 4.0);
        Vector3d stood = seen(now, corner);
        ShipPlacement before = new ShipPlacement();
        before.set(now);
        now.set(new Vector3d(1.0, 5.0, 3.0), new Quaterniond(), new Vector3d(1.0), PIVOT);
        assertClose(stood, seen(before, corner));
    }

    /** Where the record puts a point of the section, as ShipTerrainStage reads it. */
    private static Vector3d seen(ShipPlacement placement, Vector3dc point) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer rows = stack.calloc(48);
            placement.write(20_480_000, 96, 20_480_000, CAMERA, MemoryUtil.memAddress(rows));
            float bias = VertexBuilder.CompressedVertexBuilder.POS_OFFSET;
            float x = (float) point.x() + bias;
            float y = (float) point.y() + bias;
            float z = (float) point.z() + bias;
            return new Vector3d(along(rows, 0, x, y, z), along(rows, 16, x, y, z), along(rows, 32, x, y, z));
        }
    }

    private static float along(ByteBuffer rows, int at, float x, float y, float z) {
        return rows.getFloat(at) * x + rows.getFloat(at + 4) * y + rows.getFloat(at + 8) * z + rows.getFloat(at + 12);
    }

    private static void assertClose(Vector3dc expected, Vector3dc actual) {
        assertEquals(0.0, expected.distance(actual), 1.0e-4, expected + " but " + actual);
    }
}
