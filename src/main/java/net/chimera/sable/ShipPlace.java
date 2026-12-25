// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable;

import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.companion.math.Pose3d;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import net.minecraft.core.Vec3i;
import net.minecraft.world.entity.Entity;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3d;

/** Where the entities of ships show. Loads only where Sable is installed. */
public final class ShipPlace {
    private ShipPlace() {
    }

    /** Whether {@code entity} is kept among a ship's blocks, as a painting on its wall is. */
    public static boolean keeps(Entity entity) {
        return Sable.HELPER.getContainingClient(entity) != null;
    }

    /** Whether {@code entity} stands on a ship and moves with it. */
    public static boolean carries(Entity entity) {
        return Sable.HELPER.getTrackingSubLevel(entity) != null;
    }

    /**
     * Sets {@code place}, from {@code origin}, to where the ship shows what it stores at {@code at}, turned as the
     * ship is; leaves it for an entity no ship keeps. On any thread: Sable's own render pose is the render thread's.
     */
    public static void of(Entity entity, Vector3d at, Vec3i origin, float partialTick, Matrix4f place) {
        ClientSubLevel ship = Sable.HELPER.getContainingClient(entity);
        if (ship == null) return;
        Pose3d pose = ship.lastPose().lerp(ship.logicalPose(), partialTick, new Pose3d());
        pose.transformPosition(at).sub(origin.getX(), origin.getY(), origin.getZ());
        place.translationRotate((float) at.x, (float) at.y, (float) at.z, new Quaternionf(pose.orientation()));
    }
}
