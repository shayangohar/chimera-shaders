// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE;
import static org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
import static org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_SRC_ALPHA;
import static org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ZERO;

import java.util.Arrays;
import java.util.Objects;
import net.chimera.testing.HeadlessVulkan;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

/** The fade from the game's terrain into LODs, drawn over a flat world 80 blocks down. */
final class LodFadeTest {
    /** Half visible round the end of 16 chunks. */
    private static final float NEAR = 130;
    private static final float CUT = NEAR + 16;
    private static final int GAME_COLOUR = 0xFF00FF00;
    private static final int LOD_COLOUR = 0xFF0000FF;
    /** Where the game has terrain. */
    private static final float LOADED = 256;
    private static final int[] OVER = {VK_BLEND_FACTOR_SRC_ALPHA, VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA,
            VK_BLEND_FACTOR_ZERO, VK_BLEND_FACTOR_ONE};

    private final Vector3f[] ground = Ground.seen(ray -> Ground.level(ray, -80));
    private final Vector3f[] loaded = Arrays.stream(ground).map(at -> at != null && Math.abs(at.x) < LOADED
            && Math.abs(at.z) < LOADED ? at : null).toArray(Vector3f[]::new);

    private static ScreenDraw.Image image(float[] depths) {
        return ScreenDraw.Image.depth(Ground.WIDTH, Ground.HEIGHT, depths);
    }

    private static ScreenDraw.Image plain(int colour) {
        return ScreenDraw.Image.plain(Ground.WIDTH, Ground.HEIGHT, colour);
    }

    private static int[] faded(Vector3f[] lods, Vector3f[] game, boolean lodsOnly, boolean bottomUp) {
        return faded(lods, game, new LodFade.Kind(lodsOnly, false), bottomUp);
    }

    private static int[] faded(Vector3f[] lods, Vector3f[] game, LodFade.Kind kind, boolean bottomUp) {
        LodFrameValues.View view = new LodFrameValues.View(Ground.LODS, Ground.GAME, 143, NEAR, 9000, 4096, 320);
        ScreenDraw.Image behind = image(Ground.depths(lods, Ground.LODS, 0));
        ScreenDraw.Image before = image(Ground.depths(game, Ground.GAME, 1));
        try (ScreenDraw screen = new ScreenDraw()) {
            return screen.draw("fade", plain(GAME_COLOUR), OVER, LodFade.BYTES,
                    to -> LodFade.write(to, view, kind, Ground.WIDTH, Ground.HEIGHT, bottomUp),
                    plain(LOD_COLOUR), bottomUp ? behind.turnedOver() : behind,
                    bottomUp ? before.turnedOver() : before);
        }
    }

    @Test
    void theGamesTerrainGivesWayWithDistance() {
        HeadlessVulkan.assumeEnabled();
        int[] picture = faded(ground, loaded, false, false);
        int near = 0;
        int between = 0;
        int far = 0;
        for (int i = 0; i < picture.length; i++) {
            float along = loaded[i] == null ? 0 : Math.clamp((loaded[i].length() / CUT - 1.5F) / 0.4F, 0, 1);
            float share = along * along * (3 - 2 * along);
            assertEquals(255 * share, picture[i] & 255, 2, i % Ground.WIDTH + ", " + i / Ground.WIDTH);
            assertEquals(255 * (1 - share), picture[i] >> 8 & 255, 2);
            assertEquals(255, picture[i] >>> 24, "its alpha stays");
            if (loaded[i] == null) continue;
            if (share == 0) near++;
            else if (share < 1) between++;
            else far++;
        }
        assertTrue(near > 1000 && between > 300 && far > 100, near + " near, " + between + " between, " + far + " far");
        int[] turned = ScreenDraw.turnedOver(Ground.WIDTH, faded(ground, loaded, false, true));
        for (int i = 0; i < picture.length; i++) {
            for (int channel = 0; channel < 32; channel += 8) {
                // a GPU may round a pixel the other way there
                assertEquals(picture[i] >> channel & 255, turned[i] >> channel & 255, 1, "rows as OpenGL has them");
            }
        }
    }

    @Test
    void mountainsStayWholeAgainstSkyAndClouds() {
        HeadlessVulkan.assumeEnabled();
        int[] untouched = plain(GAME_COLOUR).texels();
        assertArrayEquals(untouched, faded(new Vector3f[ground.length], loaded, false, false), "sky");
        // the camera is at 143, and the world ends at 320
        Vector3f[] mountain = Ground.seen(ray -> ray.mul(300, new Vector3f()));
        assertArrayEquals(untouched, faded(Ground.seen(ray -> Ground.level(ray, 200)), mountain, false, false),
                "clouds");
        Vector3f[] below = Ground.seen(ray -> Ground.level(ray, 150));
        int[] picture = faded(below, mountain, false, false);
        for (int i = 0; i < picture.length; i++) {
            assertEquals(below[i] == null ? GAME_COLOUR : LOD_COLOUR, picture[i], "a mountain of theirs");
        }
        assertTrue(Arrays.stream(below).anyMatch(Objects::nonNull));
    }

    /** With anti-aliasing an edge of LODs moves by a pixel, and the pixels on both sides of it are partly sky. */
    @Test
    void nothingFadesNextToAnEdgeThatMoves() {
        HeadlessVulkan.assumeEnabled();
        Vector3f[] mountain = Ground.seen(ray -> ray.mul(300, new Vector3f()));
        Vector3f[] below = Ground.seen(ray -> Ground.level(ray, 150));
        int[] picture = faded(below, mountain, new LodFade.Kind(false, true), false);
        int kept = 0;
        for (int row = 1; row < Ground.HEIGHT - 1; row++) {
            for (int i = row * Ground.WIDTH + 1; i < (row + 1) * Ground.WIDTH - 1; i++) {
                int land = 0;
                for (int j = 0; j < 9; j++) if (below[i + (j / 3 - 1) * Ground.WIDTH + j % 3 - 1] != null) land++;
                assertEquals(land == 9 ? LOD_COLOUR : GAME_COLOUR, picture[i], i % Ground.WIDTH + ", " + row);
                if (land < 9 && below[i] != null) kept++;
            }
        }
        assertTrue(kept > 100, kept + " on the edge");
    }

    @Test
    void lodsAloneShowNothingOfTheGames() {
        HeadlessVulkan.assumeEnabled();
        assertArrayEquals(plain(LOD_COLOUR).texels(), faded(new Vector3f[ground.length], loaded, true, false));
    }
}
