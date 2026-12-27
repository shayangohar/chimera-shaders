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
import java.util.function.LongConsumer;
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

    /** What is left of white, 0 to 255. */
    private static int[] left(Vector3f[] lods, DhApiFogRenderParam fog, boolean bottomUp) {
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
        int[] picture;
        try (ScreenDraw screen = new ScreenDraw()) {
            int[] found = screen.draw("occlusion", new ScreenDraw.Image(VK_FORMAT_R32_UINT, width, height,
                    new int[width * height]), new int[0], LodFrameValues.BYTES, frame, read);
            picture = screen.draw("occlude", ScreenDraw.Image.plain(Ground.WIDTH, Ground.HEIGHT, WHITE), DARKEN,
                    LodFrameValues.BYTES, frame, read, new ScreenDraw.Image(VK_FORMAT_R32_UINT, width, height, found));
        }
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
}
