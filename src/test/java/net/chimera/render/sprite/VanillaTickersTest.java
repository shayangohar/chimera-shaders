// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Which sprites the GPU animates. */
final class VanillaTickersTest {
    private static SpriteMixins mixins;

    @BeforeAll
    static void applyMixins() throws ReflectiveOperationException {
        mixins = new SpriteMixins();
    }

    @Test
    void whatVanillaDoesNotDoAloneStaysWithItsTicker() throws ReflectiveOperationException {
        mixins.run(Kept.class);
    }

    @Test
    void theSmallestSpritesFillTheBudget() throws ReflectiveOperationException {
        mixins.run(Budget.class);
    }

    @Test
    void theBudgetFollowsTheDevice() {
        long megabyte = 1L << 20;
        long unlimited = 0xFFFFFFFFL;
        assertEquals(64 * megabyte, AtlasAnimations.budget(512 * megabyte, unlimited));
        assertEquals(256 * megabyte, AtlasAnimations.budget(4096 * megabyte, unlimited));
        assertEquals(256 * megabyte, AtlasAnimations.budget(24576 * megabyte, unlimited));
        assertEquals(112 * megabyte, AtlasAnimations.budget(16384 * megabyte, 128 * megabyte), "rounding bits too");
    }

    static final class Kept implements Runnable {
        @Override
        public void run() {
            SpriteScene scene = new SpriteScene(256);
            scene.add(16, 64, "'frametime': 5000");
            scene.add(16, 64, "'interpolate': true, 'frametime': 1024");
            assertEquals(2, scene.read().size(), "vanilla's own");
            scene.addModded(16, 64, "'frametime': 2");
            scene.add(16, 64, "'interpolate': true, 'frametime': 1025");
            var shifted = scene.add(16, 64, "'frametime': 2");
            scene.place(shifted, 100, 200);
            assertEquals(6, scene.tickers.size());
            assertEquals(3, scene.read().size(), "a mod's contents, too long a blend, no exact place for a level");
            try {
                VanillaTickers vanilla = new VanillaTickers();
                assertEquals(Set.of(), vanilla.foreignMixins());
                TextureAtlasSprite.Ticker game = scene.tickers.getFirst();
                assertNotNull(vanilla.read(game, SpriteScene.LEVELS));
                assertNull(vanilla.read(game, SpriteScene.LEVELS - 1), "more levels than the atlas");
                assertNull(vanilla.read(new TextureAtlasSprite.Ticker() {
                    @Override
                    public void tickAndUpload() {
                        game.tickAndUpload();
                    }

                    @Override
                    public void close() {
                        game.close();
                    }
                }, SpriteScene.LEVELS), "a mod's wrapper");
            } catch (ReflectiveOperationException failure) {
                throw new AssertionError(failure);
            }
        }
    }

    static final class Budget implements Runnable {
        @Override
        public void run() {
            SpriteScene scene = new SpriteScene(256);
            scene.add(64, 128, "");
            scene.add(16, 32, "");
            scene.add(16, 32, "'interpolate': true, 'frametime': 2");
            List<AnimatedSprite> sprites = scene.read();
            int frame = 256 + 64 + 16 + 4 + 1;
            // four tiles for the first level and one for each other
            int job = SpriteShader.JOB_WORDS + 8 * SpriteShader.TILE_WORDS;
            long bytes = (2L * frame + job) * Integer.BYTES;
            assertEquals(bytes, sprites.get(1).bytes());
            assertEquals(bytes, sprites.get(2).bytes());
            assertEquals(List.of(), AtlasAnimations.fitting(sprites, 0));
            assertEquals(sprites.subList(1, 3), AtlasAnimations.fitting(sprites, 2 * bytes));
            assertEquals(1, AtlasAnimations.fitting(sprites, 2 * bytes - 1).size());
            assertEquals(sprites, AtlasAnimations.fitting(sprites, 1 << 20));
        }
    }
}
