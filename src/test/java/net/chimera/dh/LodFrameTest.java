// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;
import com.seibel.distanthorizons.api.objects.math.DhApiMat4f;
import com.seibel.distanthorizons.api.objects.math.DhApiVec3i;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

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

    /** What is drawn of a section with its corner at {@code origin}, as first quads and counts. */
    static List<int[]> runs(byte[] quads, Matrix4f clip, float... origin) {
        LodFrame frame = new LodFrame();
        frame.begin(seen(clip, new Matrix4f()), new Vec3(-origin[0], -origin[1], -origin[2]));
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
        assertEquals(HILLS.length / 32, drawn(projection, new Matrix4f().rotateX(1), new Vec3(-300, 90, 1200)));
    }
}
