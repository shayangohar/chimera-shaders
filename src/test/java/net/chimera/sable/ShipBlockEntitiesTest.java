// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.chimera.render.ShadowCullingFrustum;
import net.chimera.shaderpack.ShadowCullingPlan.Culler;
import net.chimera.shaderpack.ShadowCullingPlan.Mode;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

/** Which of a ship's sections cast the shadows of their block entities. */
final class ShipBlockEntitiesTest {
    /** Keeps what comes within 64 blocks of the camera. */
    private static final ShadowCullingFrustum NEAR =
            new ShadowCullingFrustum(new Culler(Mode.DISTANCE, 64.0, 0.0), new Matrix4f(), new Vector3f());

    @Test
    void aSectionIsJudgedWhereTheShipStands() {
        assertTrue(ShipBlockEntities.kept(NEAR, new Matrix4f().translation(40.0F, 0.0F, 0.0F), 0.0F, 0.0F, 0.0F));
        assertFalse(ShipBlockEntities.kept(NEAR, new Matrix4f().translation(80.0F, 0.0F, 0.0F), 0.0F, 0.0F, 0.0F));
    }

    @Test
    void aTurnedShipBringsAFarSectionNear() {
        // 100 blocks along the ship's x, which the turn points back at the camera
        assertFalse(ShipBlockEntities.kept(NEAR, new Matrix4f().translation(60.0F, 0.0F, 0.0F), 60.0F, 0.0F, 0.0F));
        assertTrue(ShipBlockEntities.kept(NEAR, new Matrix4f().translation(60.0F, 0.0F, 0.0F)
                .rotateY((float) Math.PI), 60.0F, 0.0F, 0.0F));
    }

    @Test
    void aShrunkenShipReachesLessFar() {
        assertTrue(ShipBlockEntities.kept(NEAR, new Matrix4f().scale(0.5F), 100.0F, 0.0F, 0.0F));
        assertFalse(ShipBlockEntities.kept(NEAR, new Matrix4f(), 100.0F, 0.0F, 0.0F));
    }
}
