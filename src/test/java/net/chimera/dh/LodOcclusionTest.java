// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE;
import static org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_SRC_ALPHA;
import static org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ZERO;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32_UINT;

import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiFogRenderParam;
import java.awt.Color;
import java.util.Arrays;
import java.util.Comparator;
import java.util.function.LongConsumer;
import java.util.stream.IntStream;
import net.chimera.testing.HeadlessVulkan;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

/** Ambient occlusion of made-up LODs: a wall that stands on flat ground, 60 blocks ahead and 20 down. */
final class LodOcclusionTest {
    private static final int WHITE = 0xFFFFFFFF;
    private static final int[] DARKEN = {VK_BLEND_FACTOR_ZERO, VK_BLEND_FACTOR_SRC_ALPHA, VK_BLEND_FACTOR_ZERO,
            VK_BLEND_FACTOR_ONE};
    private static final Vector3f AHEAD = Ground.VIEW.invert(new Matrix4f())
            .transformDirection(new Vector3f(0, 0, -1)).mul(1, 0, 1).normalize();

    private static Vector3f ground(Vector3f ray, float scale) {
        return Ground.level(ray, -20 * scale);
    }

    private static Vector3f corner(Vector3f ray, float scale) {
        float blocks = 60 * scale / ray.dot(AHEAD);
        Vector3f wall = blocks > 0 && ray.y * blocks < 10 * scale ? ray.mul(blocks, new Vector3f()) : null;
        Vector3f floor = ground(ray, scale);
        return wall == null || floor != null && floor.length() < wall.length() ? floor : wall;
    }

    private static int[] left(Vector3f[] lods, DhApiFogRenderParam fog, boolean bottomUp) {
        try (ScreenDraw screen = new ScreenDraw()) {
            return left(screen, lods, fog, bottomUp);
        }
    }

    /** What is left of white, 0 to 255. */
    private static int[] left(ScreenDraw screen, Vector3f[] lods, DhApiFogRenderParam fog, boolean bottomUp) {
        ScreenDraw.Image depth = ScreenDraw.Image.depth(Ground.WIDTH, Ground.HEIGHT,
                Ground.depths(lods, Ground.LODS, 0));
        ScreenDraw.Image read = bottomUp ? depth.turnedOver() : depth;
        LodFrameValues.View view = new LodFrameValues.View(Ground.LODS, Ground.GAME, 80, 7.5F, 9000, 4096, 320);
        LongConsumer frame = to -> {
            LodFrameValues.write(to, view, LodDrawTest.settings(0, false), fog);
            LodFrameValues.writePixel(to + LodFrameValues.PIXEL, Ground.WIDTH, Ground.HEIGHT, bottomUp);
        };
        int width = LodOcclusion.half(Ground.WIDTH);
        int height = LodOcclusion.half(Ground.HEIGHT);
        ScreenDraw.Image half = new ScreenDraw.Image(VK_FORMAT_R32_UINT, width, height, new int[width * height]);
        ScreenDraw.Image found = half.with(screen.draw("occlusion", half, new int[0], LodFrameValues.BYTES, frame,
                read));
        ScreenDraw.Image smoothed = half.with(screen.draw("occlusion_smooth", half, new int[0], LodFrameValues.BYTES,
                frame, found));
        int[] picture = screen.draw("occlude", ScreenDraw.Image.plain(Ground.WIDTH, Ground.HEIGHT, WHITE), DARKEN,
                LodFrameValues.BYTES, frame, read, smoothed);
        if (bottomUp) picture = ScreenDraw.turnedOver(Ground.WIDTH, picture);
        for (int pixel : picture) assertEquals(255, pixel >>> 24, "its alpha stays");
        return Arrays.stream(picture).map(pixel -> pixel & 255).toArray();
    }

    @Test
    void flatGroundAndSkyStayAsTheyAre() {
        HeadlessVulkan.assumeEnabled();
        for (int left : left(Ground.seen(ray -> ground(ray, 1)), null, false)) assertTrue(left >= 253, left + "");
    }

    @Test
    void theFootOfAWallIsDarkAndSmooth() {
        HeadlessVulkan.assumeEnabled();
        Vector3f[] seen = Ground.seen(ray -> corner(ray, 1));
        int[] left = left(seen, null, false);
        double foot = 0;
        double squares = 0;
        int count = 0;
        for (int i = 0; i < left.length; i++) {
            if (seen[i] == null) {
                assertEquals(255, left[i], "sky");
                continue;
            }
            // from the edge between the two
            float blocks = Math.max(60 - seen[i].dot(AHEAD), seen[i].y + 20);
            if (blocks > 5) assertTrue(left[i] >= 250, blocks + " away: " + left[i]);
            if (blocks > 0.5F) continue;
            foot += left[i];
            squares += left[i] * left[i];
            count++;
        }
        assertTrue(count > 500, count + "");
        foot /= count;
        assertTrue(foot > 160 && foot < 225, foot + " at the foot");
        double noise = Math.sqrt(squares / count - foot * foot);
        assertTrue(noise < 12, noise + " of noise at " + foot);
        int[] turned = left(seen, null, true);
        double apart = 0;
        for (int i = 0; i < left.length; i++) apart += Math.abs(turned[i] - left[i]);
        assertTrue(apart / left.length < 1, apart / left.length + " apart with rows as OpenGL has them");
    }

    /** Far off the pattern is finer than the pixels, and in fog there is nothing to darken. */
    @Test
    void distanceAndFogTakeItAway() {
        HeadlessVulkan.assumeEnabled();
        int[] far = left(Ground.seen(ray -> corner(ray, 30)), null, false);
        assertTrue(Arrays.stream(far).allMatch(left -> left == 255), "1800 blocks away");
        int[] fogged = left(Ground.seen(ray -> corner(ray, 1)), LodDrawTest.fog(Color.WHITE, 0, 0.001F), false);
        int[] untouched = new int[fogged.length];
        Arrays.fill(untouched, 255);
        assertArrayEquals(untouched, fogged);
    }

    /** A box in front of a cliff far behind it draws no line round itself, whichever pixels its edges fall on. */
    @Test
    void whatIsFarBehindGetsNoOutline() {
        HeadlessVulkan.assumeEnabled();
        try (ScreenDraw screen = new ScreenDraw()) {
            for (float moved = 0; moved < 0.4F; moved += 0.09F) noOutline(screen, 12 + moved);
        }
    }

    private static void noOutline(ScreenDraw screen, float edge) {
        Vector3f[] seen = Ground.seen(ray -> {
            float blocks = 100 / ray.dot(AHEAD);
            if (blocks <= 0) return null;
            Vector3f near = ray.mul(blocks, new Vector3f());
            boolean box = Math.abs(near.x - 100 * AHEAD.x) < edge && Math.abs(near.y + 36) < edge;
            return box ? near : ray.mul(blocks * 1.3F, new Vector3f());
        });
        int[] left = left(screen, seen, null, false);
        int darkest = IntStream.range(0, left.length).boxed().min(Comparator.comparingInt(i -> left[i])).orElseThrow();
        assertTrue(left[darkest] >= 245, "%s: %s at %s, %s".formatted(edge, left[darkest], darkest % Ground.WIDTH,
                darkest / Ground.WIDTH));
    }

    /** Steps of a block up a rolling hillside, from {@code camera} 40 blocks over its foot. */
    private static Vector3f terraces(Vector3f ray, Vector3f camera) {
        int x = (int) Math.floor(camera.x);
        int z = (int) Math.floor(camera.z);
        int stepX = ray.x > 0 ? 1 : -1;
        int stepZ = ray.z > 0 ? 1 : -1;
        float blocks = 0;
        while (blocks < 200) {
            float nextX = (x + (stepX + 1) / 2 - camera.x) / ray.x;
            float nextZ = (z + (stepZ + 1) / 2 - camera.z) / ray.z;
            double slope = 0.2 * (x * AHEAD.x + z * AHEAD.z) + 4 * Math.sin(x / 19.0) + 4 * Math.cos(z / 23.0);
            float top = (float) Math.floor(slope) - 40 - camera.y;
            if (ray.y * blocks <= top) return ray.mul(blocks, new Vector3f());
            float next = Math.min(nextX, nextZ);
            if (ray.y * next <= top) return ray.mul(top / ray.y, new Vector3f());
            if (nextX < nextZ) x += stepX;
            else z += stepZ;
            blocks = next;
        }
        return null;
    }

    /** Where steps are a few pixels high, each bit of ground keeps its light while the camera moves over it. */
    @Test
    void aFarHillsideDoesNotShimmer() {
        HeadlessVulkan.assumeEnabled();
        int frames = 8;
        int across = 256;
        // of each two by two blocks, in each frame
        double[][] light = new double[frames][across * across];
        int[][] pixels = new int[frames][across * across];
        try (ScreenDraw screen = new ScreenDraw()) {
            for (int frame = 0; frame < frames; frame++) {
                Vector3f camera = new Vector3f(0.1F, 0.03F, -0.07F).mul(frame);
                Vector3f[] seen = Ground.seen(ray -> terraces(ray, camera));
                int[] left = left(screen, seen, null, false);
                for (int i = 0; i < left.length; i++) {
                    if (seen[i] == null) continue;
                    int place = (int) Math.floor((seen[i].x + camera.x) / 2) + across / 2
                            + ((int) Math.floor((seen[i].z + camera.z) / 2) + across / 2) * across;
                    light[frame][place] += left[i];
                    pixels[frame][place]++;
                }
            }
        }
        double varied = 0;
        double taken = 0;
        int places = 0;
        for (int place = 0; place < across * across; place++) {
            int at = place;
            if (Arrays.stream(pixels).mapToInt(frame -> frame[at]).min().orElse(0) < 40) continue;
            double[] means = IntStream.range(0, frames).mapToDouble(frame -> light[frame][at] / pixels[frame][at])
                    .toArray();
            double mean = Arrays.stream(means).average().orElse(0);
            varied += Arrays.stream(means).map(each -> (each - mean) * (each - mean)).sum() / frames;
            taken += 255 - mean;
            places++;
        }
        assertTrue(places > 300, places + " places");
        assertTrue(taken / places > 15, taken / places + " taken");
        double shimmer = Math.sqrt(varied / places);
        assertTrue(shimmer < 2.5, shimmer + " of shimmer");
    }
}
