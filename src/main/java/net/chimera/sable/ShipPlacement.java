// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable;

import net.vulkanmod.render.vertex.VertexBuilder;
import org.joml.Matrix3d;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryUtil;

/**
 * Where a ship stands in one frame. In doubles until it is near the camera: a ship's blocks are stored where a float
 * steps by two blocks.
 */
final class ShipPlacement {
    /** What VulkanMod's compressed vertices leave out of every position. */
    private static final double BIAS = -VertexBuilder.CompressedVertexBuilder.POS_OFFSET;
    private final Matrix3d turn = new Matrix3d();
    private final Vector3d position = new Vector3d();
    private final Vector3d pivot = new Vector3d();
    private final Vector3d origin = new Vector3d();

    /** @param pivot what {@code position} is the place of, where the ship's blocks are stored */
    void set(Vector3dc position, Quaterniondc orientation, Vector3dc scale, Vector3dc pivot) {
        this.position.set(position);
        this.pivot.set(pivot);
        turn.rotation(orientation).scale(scale);
    }

    void set(ShipPlacement other) {
        position.set(other.position);
        pivot.set(other.pivot);
        turn.set(other.turn);
    }

    /** Writes ShipTerrainStage's rows for the section at x, y, z: its vertices to the camera's space. */
    void write(int x, int y, int z, Vector3dc camera, long address) {
        turn.transform(origin.set(x + BIAS - pivot.x, y + BIAS - pivot.y, z + BIAS - pivot.z))
                .add(position).sub(camera);
        row(address, turn.m00, turn.m10, turn.m20, origin.x);
        row(address + 16, turn.m01, turn.m11, turn.m21, origin.y);
        row(address + 32, turn.m02, turn.m12, turn.m22, origin.z);
    }

    /**
     * What to add to the vertices of the section at x, y, z for where they are from the camera, along the ship's axes.
     *
     * @param camera where the ship's blocks are stored
     */
    static Vector3f offset(int x, int y, int z, Vector3dc camera) {
        return new Vector3f((float) (x + BIAS - camera.x()), (float) (y + BIAS - camera.y()),
                (float) (z + BIAS - camera.z()));
    }

    private static void row(long address, double x, double y, double z, double offset) {
        MemoryUtil.memPutFloat(address, (float) x);
        MemoryUtil.memPutFloat(address + 4, (float) y);
        MemoryUtil.memPutFloat(address + 8, (float) z);
        MemoryUtil.memPutFloat(address + 12, (float) offset);
    }
}
