// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable;

import net.chimera.render.ShadowCullingFrustum;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.phys.AABB;
import org.joml.Matrix4fc;
import org.joml.Vector3f;

/** Which of a ship's sections a pass can see, by the rules for the world's. */
final class ShipCulling {
    /** What a pass sees; boxes are relative to the camera. */
    interface Volume {
        boolean visible(float minX, float minY, float minZ, float maxX, float maxY, float maxZ);
    }

    static final Volume EVERYTHING = (minX, minY, minZ, maxX, maxY, maxZ) -> true;

    private ShipCulling() {
    }

    /** The view's, which sees everything where the pack turns culling off. */
    static Volume view(double cameraX, double cameraY, double cameraZ) {
        Frustum frustum = Minecraft.getInstance().levelRenderer.getFrustum();
        return (minX, minY, minZ, maxX, maxY, maxZ) -> frustum.isVisible(new AABB(cameraX + minX, cameraY + minY,
                cameraZ + minZ, cameraX + maxX, cameraY + maxY, cameraZ + maxZ));
    }

    /**
     * Whether {@code volume} sees a section of a ship.
     *
     * @param placed the ship's transform, from its pivot to the camera's space
     * @param x      the section's origin from the pivot, as are {@code y} and {@code z}
     */
    static boolean sees(Volume volume, Matrix4fc placed, float x, float y, float z) {
        float margin = ShadowCullingFrustum.SECTION_MARGIN;
        Vector3f min = new Vector3f();
        Vector3f max = new Vector3f();
        placed.transformAab(x - margin, y - margin, z - margin, x + 16.0F + margin, y + 16.0F + margin,
                z + 16.0F + margin, min, max);
        return volume.visible(min.x, min.y, min.z, max.x, max.y, max.z);
    }
}
