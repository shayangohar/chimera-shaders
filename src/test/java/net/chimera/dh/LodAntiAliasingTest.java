// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.*;

import java.util.Arrays;
import java.util.function.Function;
import net.chimera.testing.HeadlessVulkan;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

/** The LODs' anti-aliasing over a chequered plain 20 blocks down, whose far squares are smaller than a pixel. */
final class LodAntiAliasingTest {
    private static final int WIDTH = Ground.WIDTH;
    private static final int HEIGHT = Ground.HEIGHT;
    private static final int[] OVER = {VK_BLEND_FACTOR_SRC_ALPHA, VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA,
            VK_BLEND_FACTOR_ZERO, VK_BLEND_FACTOR_ONE};
    private static final int SKY = 0xFFFF8000;
    private static final int RED = 0xFF0000FF;
    /** Farther off nothing is drawn. */
    private static final float END = 300;

    /** What a camera sees of a scene: colours, and from where each pixel is. */
    private record Seen(int[] colours, float[] depths) {}

    private interface Scene {
        /** The colour of a place, of which {@code from} is what the camera at {@code camera} sees. */
        int colour(Vector3f from, Vec3 camera);
    }

    private static int chequered(Vector3f from, Vec3 camera) {
        boolean dark = (Math.floorDiv((int) Math.floor(from.x + camera.x), 2)
                + Math.floorDiv((int) Math.floor(from.z + camera.z), 2) & 1) == 0;
        return dark ? 0xFF204020 : 0xFFA0C0A0;
    }

    private static Vector3f plain(Vector3f ray) {
        Vector3f at = Ground.level(ray, -20);
        return at == null || at.length() > END ? null : at;
    }

    private static Vector3f ray(int pixel, Matrix4f back) {
        Vector4f ahead = back.transform(new Vector4f((pixel % WIDTH + 0.5F) / WIDTH * 2 - 1,
                1 - (pixel / WIDTH + 0.5F) / HEIGHT * 2, 0.5F, 1));
        return new Vector3f(ahead.x, ahead.y, ahead.z).div(ahead.w).normalize();
    }

    private static Seen seen(Function<Vector3f, Vector3f> surface, Scene scene, Vec3 camera, Matrix4f moved) {
        Matrix4f back = new Matrix4f(moved).invert();
        int[] colours = new int[WIDTH * HEIGHT];
        float[] depths = new float[colours.length];
        Arrays.parallelSetAll(colours, i -> {
            Vector3f at = surface.apply(ray(i, back));
            if (at == null) return SKY;
            Vector4f place = moved.transform(new Vector4f(at, 1));
            depths[i] = place.z / place.w;
            return scene.colour(at, camera);
        });
        return new Seen(colours, depths);
    }

    /** Goes through frames as the game would, one mixed with what the one before left. */
    private static final class Frames implements AutoCloseable {
        final ScreenDraw screen = new ScreenDraw();
        final boolean bottomUp;
        final ScreenDraw.Image empty = new ScreenDraw.Image(VK_FORMAT_A2B10G10R10_UNORM_PACK32, WIDTH, HEIGHT,
                new int[WIDTH * HEIGHT]);
        ScreenDraw.Image history = empty;
        final LodAntiAliasing.Last last = new LodAntiAliasing.Last();
        Matrix4f clip = Ground.LODS;
        int count;

        Frames(boolean bottomUp) {
            this.bottomUp = bottomUp;
        }

        private ScreenDraw.Image turned(ScreenDraw.Image image) {
            return bottomUp ? image.turnedOver() : image;
        }

        /** The picture that the frame leaves, over one that is all white. */
        int[] next(Function<Vector3f, Vector3f> surface, Scene scene, Vec3 camera) {
            last.beginFrame();
            Seen seen = seen(surface, scene, camera, LodAntiAliasing.off(clip, count++, WIDTH, HEIGHT));
            ScreenDraw.Image world = turned(new ScreenDraw.Image(VK_FORMAT_R8G8B8A8_UNORM, WIDTH, HEIGHT,
                    seen.colours));
            ScreenDraw.Image depth = turned(ScreenDraw.Image.depth(WIDTH, HEIGHT, seen.depths));
            Matrix4f back = last.back(clip, camera);
            float kept = last.kept(bottomUp);
            history = empty.with(screen.draw("antialias", empty, new int[0], LodAntiAliasing.BYTES,
                    to -> LodAntiAliasing.write(to, back, WIDTH, HEIGHT, bottomUp, kept), world, depth, history));
            int[] picture = screen.draw("antialias_apply", ScreenDraw.Image.plain(WIDTH, HEIGHT, -1), OVER,
                    LodAntiAliasing.BYTES, to -> LodAntiAliasing.write(to, back, WIDTH, HEIGHT, bottomUp, kept),
                    history);
            last.drew(clip, camera, bottomUp);
            return bottomUp ? ScreenDraw.turnedOver(WIDTH, picture) : picture;
        }

        @Override
        public void close() {
            screen.close();
        }
    }

    private static double green(int colour) {
        return colour >> 8 & 255;
    }

    /** The LODs' projection of a view that is turned. */
    private static Matrix4f turned(double degrees) {
        Matrix4f view = new Matrix4f().rotateX(0.35F).rotateY(0.6F + (float) Math.toRadians(degrees));
        return LodFrameValues.clip(LodFrameValuesTest.converted(LodFrameValuesTest.game()),
                LodFrameValuesTest.planes(LodFrameValuesTest.game()), LodFrameValuesTest.converted(view));
    }

    /** What a picture without steps would show: the mean of many samples in each pixel. */
    private static double[] truth(Vec3 camera, Matrix4f clip) {
        double[] mean = new double[WIDTH * HEIGHT];
        for (int i = 0; i < 64; i++) {
            float x = ((i & 7) + 0.5F) / 8 - 0.5F;
            float y = ((i >> 3) + 0.5F) / 8 - 0.5F;
            Matrix4f moved = new Matrix4f().m30(2 * x / WIDTH).m31(2 * y / HEIGHT).mul(clip);
            int[] colours = seen(LodAntiAliasingTest::plain, LodAntiAliasingTest::chequered, camera, moved).colours;
            for (int at = 0; at < mean.length; at++) mean[at] += green(colours[at]) / 64;
        }
        return mean;
    }

    private static double off(int[] picture, double[] truth, float[] depths) {
        double sum = 0;
        int count = 0;
        for (int row = 2; row < HEIGHT - 2; row++) {
            for (int at = row * WIDTH + 2; at < (row + 1) * WIDTH - 2; at++) {
                // not the edge, whose background is the test's
                if (depths[at] == 0 || depths[at - 2 * WIDTH] == 0) continue;
                sum += Math.pow(green(picture[at]) - truth[at], 2);
                count++;
            }
        }
        return Math.sqrt(sum / count);
    }

    @Test
    void edgesSettleStandingAndMoving() {
        HeadlessVulkan.assumeEnabled();
        for (double[] way : new double[][]{{0, 0}, {0.4, 0}, {0, 0.25}}) {
            Vec3 camera = Vec3.ZERO;
            Matrix4f clip = null;
            int[] picture = null;
            try (Frames frames = new Frames(false)) {
                for (int i = 0; i < 24; i++) {
                    camera = new Vec3(way[0] * i, 0, way[0] * i / 3);
                    frames.clip = clip = turned(way[1] * i);
                    picture = frames.next(LodAntiAliasingTest::plain, LodAntiAliasingTest::chequered, camera);
                }
            }
            double[] truth = truth(camera, clip);
            Seen still = seen(LodAntiAliasingTest::plain, LodAntiAliasingTest::chequered, camera, clip);
            double without = off(still.colours, truth, still.depths);
            double with = off(picture, truth, still.depths);
            assertTrue(with < without * (way[0] + way[1] == 0 ? 0.55 : 0.7), with + " with, " + without
                    + " without, " + way[0] + " blocks and " + way[1] + " degrees a frame");
        }
    }

    /** A camera at rest shows next to nothing of the steps within a pixel. */
    @Test
    void aStillPictureStaysStill() {
        HeadlessVulkan.assumeEnabled();
        int[] steps = new int[256];
        try (Frames frames = new Frames(false)) {
            int[] before = null;
            for (int i = 0; i < 40; i++) {
                int[] now = frames.next(LodAntiAliasingTest::plain, LodAntiAliasingTest::chequered, Vec3.ZERO);
                for (int at = 0; i >= 32 && at < now.length; at++) {
                    // not the edge, whose background is the test's
                    if (at >= 3 * WIDTH && now[at - 3 * WIDTH] != -1) {
                        steps[(int) Math.abs(green(now[at]) - green(before[at]))]++;
                    }
                }
                before = now;
            }
        }
        long all = Arrays.stream(steps).asLongStream().sum();
        long large = Arrays.stream(steps).skip(17).asLongStream().sum();
        assertTrue(all > 100_000 && large < all / 250, large + " steps over 16 of " + all);
    }

    @Test
    void onlyAFrameThatFollowsIsMixed() {
        LodAntiAliasing.Last last = new LodAntiAliasing.Last();
        last.beginFrame();
        assertEquals(0, last.kept(false), "the first");
        last.drew(Ground.LODS, Vec3.ZERO, false);
        last.beginFrame();
        assertEquals(LodAntiAliasing.KEPT, last.kept(false));
        assertEquals(0, last.kept(true), "rows the other way");
        last.beginFrame();
        assertEquals(0, last.kept(false), "after a frame without LODs");
        last.drew(Ground.LODS, Vec3.ZERO, false);
        last.forget();
        last.beginFrame();
        assertEquals(0, last.kept(false), "after the images went");
    }

    /** One pixel round LODs is mixed, as their edge moves that far. */
    @Test
    void theSkyStaysAsItIs() {
        HeadlessVulkan.assumeEnabled();
        int[] picture = null;
        try (Frames frames = new Frames(false)) {
            for (int i = 0; i < 4; i++) {
                picture = frames.next(LodAntiAliasingTest::plain, LodAntiAliasingTest::chequered, Vec3.ZERO);
            }
        }
        float[] depths = seen(LodAntiAliasingTest::plain, LodAntiAliasingTest::chequered, Vec3.ZERO,
                Ground.LODS).depths;
        int sky = 0;
        for (int at = 0; at + 3 * WIDTH < depths.length; at++) {
            if (depths[at] != 0 || depths[at + 3 * WIDTH] != 0) continue;
            assertEquals(-1, picture[at], at % WIDTH + ", " + at / WIDTH);
            sky++;
        }
        assertTrue(sky > 10000, sky + " of sky");
    }

    @Test
    void whatIsGoneLeavesNoTrail() {
        HeadlessVulkan.assumeEnabled();
        Function<Vector3f, Vector3f> box = ray -> {
            Vector3f far = plain(ray);
            Vector3f near = ray.mul(40, new Vector3f());
            return far != null && far.length() > 40 && Math.abs(near.x) < 8 ? near : far;
        };
        Scene red = (from, camera) -> from.y > -19 ? RED : chequered(from, camera);
        try (Frames frames = new Frames(false)) {
            int[] picture = null;
            for (int i = 0; i < 12; i++) picture = frames.next(box, red, Vec3.ZERO);
            assertTrue(Arrays.stream(picture).filter(colour -> colour == RED).count() > 1000, "a red wall");
            picture = frames.next(LodAntiAliasingTest::plain, LodAntiAliasingTest::chequered, Vec3.ZERO);
            for (int at = 0; at < picture.length; at++) {
                boolean tinted = (picture[at] & 255) > (picture[at] >> 8 & 255) + 16;
                assertFalse(tinted, Integer.toHexString(picture[at]) + " at " + at % WIDTH + ", " + at / WIDTH);
            }
        }
    }

    @Test
    void rowsMayGoEitherWay() {
        HeadlessVulkan.assumeEnabled();
        int[][] pictures = new int[2][];
        for (int i = 0; i < 2; i++) {
            try (Frames frames = new Frames(i == 1)) {
                for (int frame = 0; frame < 6; frame++) {
                    pictures[i] = frames.next(LodAntiAliasingTest::plain, LodAntiAliasingTest::chequered,
                            new Vec3(0.2 * frame, 0, 0));
                }
            }
        }
        double apart = 0;
        for (int at = 0; at < pictures[0].length; at++) {
            apart += Math.abs(green(pictures[0][at]) - green(pictures[1][at]));
        }
        assertTrue(apart / pictures[0].length < 0.3, apart / pictures[0].length + " apart");
    }
}
