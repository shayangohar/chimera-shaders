// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.shaderpack.ShadowCullingPlan.Culler;
import net.chimera.shaderpack.ShadowCullingPlan.Mode;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the shadow culling sweep guarantees for any camera and light, and how it takes inputs callers never pass. */
final class ShadowCullingFrustumTest {
    private static final List<Vector3f> LIGHTS = List.of(new Vector3f(0.0F, 1.0F, 0.0F),
            new Vector3f(1.0F, 0.0F, 0.0F), new Vector3f(0.0F, 0.0F, -1.0F), new Vector3f(0.0F, 0.0F, 1.0F),
            new Vector3f(0.3F, 0.8F, -0.5F).normalize(), new Vector3f(-0.6F, -0.2F, 0.7F).normalize(),
            new Vector3f());
    /** Box corners well clear of every plane the cameras below put a face on. */
    private static final float[] GRID = {-517.3F, -211.7F, -61.9F, -13.3F, -2.7F, 3.1F, 17.9F, 73.3F, 247.1F};

    /** A tilted perspective camera, and an orthographic one turned about the vertical. */
    private static List<Matrix4f> cameras() {
        Matrix4f perspective = new Matrix4f().perspective((float) Math.toRadians(70.0), 16.0F / 9.0F, 0.05F, 1000.0F);
        return List.of(perspective, new Matrix4f(perspective).rotateX(0.4F).rotateY(-1.1F),
                new Matrix4f().ortho(-30.0F, 30.0F, -20.0F, 20.0F, -50.0F, 50.0F).rotateY(0.7F));
    }

    private static ShadowCullingFrustum sweep(Matrix4f camera, Vector3f light) {
        return new ShadowCullingFrustum(new Culler(Mode.ADVANCED, Double.POSITIVE_INFINITY, 0.0), camera, light);
    }

    /** Whatever the light, a small box around a point the camera sees is kept. */
    @Test
    void whatTheCameraSeesIsKept() {
        for (Matrix4f camera : cameras()) {
            Matrix4f unproject = new Matrix4f(camera).invert();
            for (Vector3f light : LIGHTS) {
                ShadowCullingFrustum sweep = sweep(camera, light);
                for (int i = -3; i <= 3; i++) {
                    for (int j = -3; j <= 3; j++) {
                        for (int k = -3; k <= 3; k++) {
                            Vector3f seen = unproject.transformProject(0.3F * i, 0.3F * j, 0.3F * k, new Vector3f());
                            assertTrue(sweep.visible(seen.x - 0.01F, seen.y - 0.01F, seen.z - 0.01F,
                                    seen.x + 0.01F, seen.y + 0.01F, seen.z + 0.01F), seen + " with light " + light);
                        }
                    }
                }
            }
        }
    }

    /** With the view ended at the last terrain, whatever terrain the camera sees can still be shaded from anywhere. */
    @Test
    void whatShadesTerrainInViewIsKeptWhereTheViewEndsWithIt() {
        Random random = new Random(3);
        double below = 90;
        double above = 40;
        ShadowCullingFrustum.Extent ground = TerrainBatches.extent(96, false, below, above);
        int shaded = 0;
        int dropped = 0;
        for (int trial = 0; trial < 400; trial++) {
            Matrix4f camera = new Matrix4f().perspective(1.2F, 1.7F, 0.05F, 384)
                    .rotateX((random.nextFloat() - 0.5F) * 3).rotateY(random.nextFloat() * 7);
            Vector3f light = new Vector3f(random.nextFloat() - 0.5F, random.nextFloat() * 0.5F,
                    random.nextFloat() - 0.5F).normalize();
            Culler culler = new Culler(Mode.ADVANCED, Double.POSITIVE_INFINITY, 0.0);
            ShadowCullingFrustum ended = new ShadowCullingFrustum(culler, camera, light, ground);
            ShadowCullingFrustum whole = new ShadowCullingFrustum(culler, camera, light);
            for (int i = 0; i < 40; i++) {
                double turn = random.nextDouble() * 7;
                double out = ground.side() * random.nextDouble();
                Vector3f point = new Vector3f((float) (Math.cos(turn) * out),
                        (float) (random.nextDouble() * (below + above) - below), (float) (Math.sin(turn) * out));
                boolean seen = camera.testPoint(point.x, point.y, point.z);
                Vector3f caster = new Vector3f(light).mul(random.nextFloat() * 300).add(point);
                boolean kept = ended.visible(caster.x, caster.y, caster.z, caster.x, caster.y, caster.z);
                if (seen) {
                    shaded++;
                    assertTrue(kept, caster + " shades " + point);
                }
                Vector3f anywhere = new Vector3f(random.nextFloat() - 0.5F, random.nextFloat() - 0.5F,
                        random.nextFloat() - 0.5F).mul(400);
                float x = anywhere.x;
                float y = anywhere.y;
                float z = anywhere.z;
                if (whole.visible(x, y, z, x, y, z) && !ended.visible(x, y, z, x, y, z)) dropped++;
            }
        }
        assertTrue(shaded > 500 && dropped > 500, shaded + " shaded, " + dropped + " dropped");
    }

    /** A ship past the last terrain is there to be shaded too, so the view ends behind it. */
    @Test
    void whatShadesAShipPastTheTerrainIsKept() {
        Random random = new Random(5);
        ShadowCullingFrustum.Extent ground = TerrainBatches.extent(96, false, 90, 40);
        assertEquals(ground, ground.with(-60, -20, -60, 60, 30, 60), "a ship over the terrain changes nothing");
        ShadowCullingFrustum.Extent both = ground.with(-40, 20, -340, 60, 70, -260);
        Matrix4f camera = new Matrix4f().perspective(1.2F, 1.7F, 0.05F, 384);
        Culler culler = new Culler(Mode.ADVANCED, Double.POSITIVE_INFINITY, 0.0);
        int needed = 0;
        for (int trial = 0; trial < 400; trial++) {
            Vector3f point = new Vector3f(random.nextFloat() * 100 - 40, random.nextFloat() * 50 + 20,
                    random.nextFloat() * 80 - 340);
            assertTrue(camera.testPoint(point.x, point.y, point.z), "the camera sees the ship");
            Vector3f light = new Vector3f(random.nextFloat() - 0.5F, random.nextFloat(), random.nextFloat() - 0.5F)
                    .normalize();
            Vector3f caster = new Vector3f(light).mul(random.nextFloat() * 200).add(point);
            assertTrue(new ShadowCullingFrustum(culler, camera, light, both)
                    .visible(caster.x, caster.y, caster.z, caster.x, caster.y, caster.z), caster + " shades " + point);
            if (!new ShadowCullingFrustum(culler, camera, light, ground)
                    .visible(caster.x, caster.y, caster.z, caster.x, caster.y, caster.z)) needed++;
        }
        assertTrue(needed > 100, needed + " casters the terrain's extent leaves out");
    }

    /** A kept caster moved toward the light is still kept: whatever it shaded, it still shades. */
    @Test
    void keptBoxesStayKeptTowardTheLight() {
        for (Matrix4f camera : cameras()) {
            for (Vector3f light : LIGHTS) {
                ShadowCullingFrustum sweep = sweep(camera, light);
                Vector3f step = new Vector3f(light).mul(400.0F);
                for (float x : GRID) {
                    for (float y : GRID) {
                        for (float z : GRID) {
                            if (!sweep.visible(x, y, z, x + 1.0F, y + 1.0F, z + 1.0F)) continue;
                            float movedX = x + step.x;
                            float movedY = y + step.y;
                            float movedZ = z + step.z;
                            assertTrue(sweep.visible(movedX, movedY, movedZ, movedX + 1.0F, movedY + 1.0F,
                                    movedZ + 1.0F), x + ", " + y + ", " + z + " moved along " + light);
                        }
                    }
                }
            }
        }
    }

    /** A box with no coordinates and a camera with no frustum keep rather than throw or cull. */
    @Test
    void degenerateInputsKeep() {
        float nan = Float.NaN;
        Matrix4f camera = new Matrix4f().perspective(1.0F, 1.0F, 0.1F, 100.0F);
        Vector3f light = new Vector3f(0.0F, 1.0F, 0.0F);
        for (Mode mode : Mode.values()) {
            ShadowCullingFrustum frustum = new ShadowCullingFrustum(new Culler(mode, 64.0, 32.0), camera, light);
            assertTrue(frustum.visible(nan, nan, nan, nan, nan, nan), mode + ": a box of NaN is drawn");
            assertEquals(mode == Mode.SAFE_ZONE, frustum.forced(nan, nan, nan, nan, nan, nan), mode + ": forced");
        }
        ShadowCullingFrustum flat = sweep(new Matrix4f().zero(), light);
        for (float x : GRID) {
            assertTrue(flat.visible(x, x, x, x + 1.0F, x + 1.0F, x + 1.0F), "a zero camera matrix culls nothing");
        }
    }
}
