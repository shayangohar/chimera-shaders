// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;
import com.seibel.distanthorizons.api.objects.math.DhApiMat4f;
import com.seibel.distanthorizons.api.objects.math.DhApiVec3i;
import net.chimera.render.ShadowCullingFrustum;
import net.chimera.render.vertex.TerrainFaces;
import net.chimera.shaderpack.ShadowCullingPlan;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A frame leaves out what is turned from the point it is seen from, and nothing where there is no such point. */
final class LodFrameTest {
    private static final int WIDTH = 64;
    private static final byte[] HILLS = Quads.compact(0, Quads.hills(40, 100, 200, 255, (byte) 0));

    private static DhApiMat4f converted(Matrix4f matrix) {
        return new DhApiMat4f(matrix.transpose(new Matrix4f()).get(new float[16]));
    }

    private static DhApiRenderParam seen(Matrix4f projection, Matrix4f view) {
        DhApiRenderParam param = new DhApiRenderParam();
        param.mcProjectionMatrix.set(converted(projection));
        param.dhProjectionMatrix.set(converted(projection));
        param.mcModelViewMatrix.set(converted(view));
        return param;
    }

    private static LodPages.Range stored(byte[] quads) {
        return new LodPages(new LodPagesTest.Pretend()).store(ByteBuffer.allocateDirect(quads.length).put(quads)
                .flip(), LodPages.Kind.SOLID);
    }

    /**
     * What Chimera's own shaders draw of a section with its corner at {@code origin}, as first quads and counts.
     *
     * @param cut less than 0 in a world that bends
     */
    static List<int[]> runs(byte[] quads, Matrix4f clip, float cut, float... origin) {
        LodFrame frame = new LodFrame();
        frame.begin(seen(clip, new Matrix4f()), new Vec3(-origin[0], -origin[1], -origin[2]));
        if (cut >= 0) frame.place(clip, cut, 0);
        frame.solid.add(stored(quads), frame.section(new DhApiVec3i(0, 0, 0)));
        return runs(frame.solid);
    }

    private static List<int[]> runs(LodDraws draws) {
        List<int[]> runs = new ArrayList<>();
        draws.byPage(new LodDraws.Sink() {
            @Override
            public void page(LodPages.Page page) {
            }

            @Override
            public void draw(int first, int records, int section) {
                runs.add(new int[]{first, records});
            }
        });
        return runs;
    }

    /** The quads drawn of a section at 0, 0, 0 when the game's camera is at {@code camera}. */
    private static int drawn(Matrix4f projection, Matrix4f view, Vec3 camera) {
        LodFrame frame = new LodFrame();
        frame.begin(seen(projection, view), camera);
        frame.solid.add(stored(HILLS), frame.section(new DhApiVec3i(0, 0, 0)));
        return runs(frame.solid).stream().mapToInt(run -> run[1]).sum();
    }

    /** Whether one of nine points of a quad is in view and no nearer than {@code cut}. */
    private static boolean shows(float[][] corners, Vec3 camera, Matrix4f clip, float cut) {
        for (int point = 0; point < 9; point++) {
            Vector3f place = new Vector3f(corners[0]).lerp(new Vector3f(corners[1]), 0.5F * (point % 3))
                    .sub(camera.toVector3f());
            // across the quad too, whichever way it lies
            if (point / 3 == 1) place.y = corners[0][1] - (float) camera.y;
            if (point / 3 == 2) place.x = corners[0][0] - (float) camera.x;
            Vector4f at = clip.transform(new Vector4f(place, 1));
            if (place.length() >= cut && Math.abs(at.x) <= at.w && Math.abs(at.y) <= at.w && at.z <= at.w) return true;
        }
        return false;
    }

    /** Of what is left out, each point is out of view, nearer than the cut or on a side turned away. */
    @Test
    void whatCanNotShowIsLeftOut() {
        Random random = new Random(7);
        ByteBuffer records = ByteBuffer.wrap(HILLS).order(ByteOrder.nativeOrder());
        float cut = 150;
        int none = 0;
        int near = 0;
        for (int i = 0; i < 400; i++) {
            Vec3 camera = new Vec3(random.nextInt(400) - 170, random.nextInt(400) - 50, random.nextInt(400) - 170);
            float far = i % 2 == 0 ? 6000 : Float.POSITIVE_INFINITY;
            Matrix4f clip = new Matrix4f().perspective(1.2F, 16 / 9F, 7.5F, far, true)
                    .rotateX(random.nextFloat() * 3 - 1.5F).rotateY(random.nextFloat() * 7);
            boolean[] drawn = new boolean[HILLS.length / 32];
            List<int[]> runs = runs(HILLS, clip, cut, (float) -camera.x, (float) -camera.y, (float) -camera.z);
            for (int[] run : runs) Arrays.fill(drawn, run[0], run[0] + run[1], true);
            int left = 0;
            for (int quad = 0; quad < drawn.length; quad++) {
                if (drawn[quad] || LodFacesTest.before(records, quad, (float) camera.x, (float) camera.y,
                        (float) camera.z) < 0) continue;
                left++;
                assertTrue(!shows(LodFacesTest.corners(records, quad), camera, clip, cut),
                        "quad " + quad + " shows from " + camera);
            }
            if (left == 0) continue;
            if (runs.isEmpty()) none++;
            else near++;
        }
        assertTrue(none > 50 && near > 20, none + " times nothing drawn, " + near + " times not all");
    }

    /** A pack may bend the world into view, so there only its sides are left out. */
    @Test
    void anUnplacedFrameDrawsWhatIsOutOfView() {
        Matrix4f projection = new Matrix4f().perspective(1.2F, 16 / 9F, 0.05F, Float.POSITIVE_INFINITY);
        Vec3 before = new Vec3(WIDTH / 2.0, 90, -300);
        // away from it and towards it
        assertEquals(drawn(projection, new Matrix4f(), before),
                drawn(projection, new Matrix4f().rotateY((float) Math.PI), before));
    }

    private static int facing(double x, double z) {
        return LodFacesTest.facing(HILLS, (float) x, (float) z).stream().mapToInt(run -> run[1]).sum();
    }

    @Test
    void sidesTurnedAwayAreLeftOut() {
        Matrix4f projection = new Matrix4f().perspective(1.2F, 16 / 9F, 0.05F, Float.POSITIVE_INFINITY);
        Matrix4f view = new Matrix4f().rotateX(0.4F).rotateY(2.3F);
        int all = HILLS.length / 32;
        Vec3 beside = new Vec3(-300, 90, 1200);
        assertEquals(facing(beside.x, beside.z), drawn(projection, view, beside));
        assertTrue(drawn(projection, view, beside) < all * 19 / 20, "of " + all);
        // a step moves the eye in the projection, here by twenty blocks along the view
        Matrix4f moved = new Matrix4f(projection).translate(0, 0, -20);
        Vector3f step = view.invert(new Matrix4f()).transformDirection(new Vector3f(0, 0, 20));
        Vec3 among = new Vec3(WIDTH / 2.0, 90, WIDTH / 2.0);
        assertEquals(facing(among.x + step.x, among.z + step.z), drawn(moved, view, among));
        assertTrue(drawn(moved, view, among) != drawn(projection, view, among));
    }

    /** Such as a light's view, which its caller may draw LODs in too. */
    @Test
    void aParallelViewDrawsAll() {
        Matrix4f projection = new Matrix4f().ortho(-100, 100, -100, 100, 0.05F, 1000);
        for (float yaw = 0; yaw < 6; yaw += 0.37F) {
            Matrix4f view = new Matrix4f().rotateX(1).rotateY(yaw);
            assertEquals(HILLS.length / 32, drawn(projection, view, new Vec3(-300, 90, 1200)));
        }
    }

    /** The light may see the sides that the camera doesn't. */
    @Test
    void whatCastsShadowsStaysWhole() {
        LodFrame frame = new LodFrame();
        frame.begin(seen(new Matrix4f().perspective(1.2F, 16 / 9F, 0.05F, Float.POSITIVE_INFINITY), new Matrix4f()),
                new Vec3(-300, 90, 1200));
        int section = frame.section(new DhApiVec3i(0, 0, 0));
        for (LodDraws casters : List.of(frame.casters, frame.waterCasters)) {
            casters.add(stored(HILLS), section);
            assertEquals(HILLS.length / 32, runs(casters).stream().mapToInt(run -> run[1]).sum());
        }
    }

    /** A caster goes without what turns from the light, and wholly once nothing of its own height reaches the view. */
    @Test
    void castersGoWithoutWhatShadesNothing() {
        Vector3f light = new Vector3f(0.6F, 0.7F, 0.4F).normalize();
        // level, from above the hills
        Matrix4f clip = new Matrix4f().perspective(1.2F, 16 / 9F, 0.05F, 400);
        ShadowCullingFrustum shadow = new ShadowCullingFrustum(new ShadowCullingPlan.Culler(
                ShadowCullingPlan.Mode.ADVANCED, Double.POSITIVE_INFINITY, 0), clip, light);
        int all = HILLS.length / 32;
        int lit = LodFacesTest.towards(HILLS, light).stream().mapToInt(run -> run[1]).sum();
        assertTrue(lit < all * 19 / 20, lit + " of " + all);
        // looking down on them from beyond a pack's shadow distance, they still shade the ground in view
        Matrix4f down = new Matrix4f().perspective(1.2F, 16 / 9F, 0.05F, 900).rotateX((float) Math.PI / 2);
        LodFrame above = new LodFrame();
        above.begin(seen(down, new Matrix4f()), new Vec3(WIDTH / 2.0, 600, WIDTH / 2.0));
        above.casters.add(stored(HILLS), above.section(new DhApiVec3i(0, 0, 0)));
        above.light(new ShadowCullingFrustum(new ShadowCullingPlan.Culler(ShadowCullingPlan.Mode.ADVANCED, 128, 0),
                down, light), TerrainFaces.towards(light));
        assertEquals(lit, count(runs(above.casters)), "from far above");
        for (int height : new int[]{150, 900}) {
            LodFrame frame = new LodFrame();
            Vec3 camera = new Vec3(WIDTH / 2.0, height, 300);
            frame.begin(seen(clip, new Matrix4f()), camera);
            frame.casters.add(stored(HILLS), frame.section(new DhApiVec3i(0, 0, 0)));
            assertEquals(all, count(runs(frame.casters)), "nothing may be left out");
            frame.light(shadow, TerrainFaces.towards(light));
            assertEquals(height == 150 ? lit : 0, count(runs(frame.casters)), "from " + height + " up");
        }
    }

    private static int count(List<int[]> runs) {
        return runs.stream().mapToInt(run -> run[1]).sum();
    }
}
