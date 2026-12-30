// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The batches against the game's own tickers, with the shader's work done in Java. */
final class SpriteBatchTest {
    private static SpriteMixins mixins;

    @BeforeAll
    static void applyMixins() throws ReflectiveOperationException {
        mixins = new SpriteMixins();
    }

    @Test
    void everyTickShowsWhatTheGamesTickersShow() throws ReflectiveOperationException {
        mixins.run(EveryTick.class);
    }

    @Test
    void ticksBeforeAFrameCostOneUpdate() throws ReflectiveOperationException {
        mixins.run(SeveralTicks.class);
    }

    @Test
    void anUnchangedAtlasHasNoBatch() throws ReflectiveOperationException {
        mixins.run(Unchanged.class);
    }

    @Test
    void theGamesTickersGoOnFromTheCounters() throws ReflectiveOperationException {
        mixins.run(HandedBack.class);
    }

    static final class EveryTick implements Runnable {
        @Override
        public void run() {
            SpriteScene scene = SpriteScene.everyKind();
            List<AnimatedSprite> sprites = scene.read();
            assertEquals(scene.tickers.size(), sprites.size(), "every sprite is vanilla's");
            Model model = new Model(scene, sprites);
            for (int tick = 0; tick < 700; tick++) {
                scene.tick();
                model.clock.tick();
                model.update();
                model.compare(scene, "tick " + tick);
            }
        }
    }

    static final class SeveralTicks implements Runnable {
        @Override
        public void run() {
            SpriteScene scene = SpriteScene.everyKind();
            Model model = new Model(scene, scene.read());
            for (int frame = 0; frame < 200; frame++) {
                for (int tick = 0; tick <= frame % 4; tick++) {
                    scene.tick();
                    model.clock.tick();
                }
                model.update();
                model.compare(scene, "frame " + frame);
            }
        }
    }

    static final class Unchanged implements Runnable {
        @Override
        public void run() {
            SpriteScene scene = new SpriteScene(64);
            scene.add(16, 32, "'frametime': 4");
            scene.add(16, 32, "'frames': [1, 1, 1, 0], 'interpolate': true");
            Model model = new Model(scene, scene.read());
            assertTrue(model.batch.collect(model.clock), "the first batch writes every sprite");
            assertEquals(2, model.batch.jobs().getInt(Integer.BYTES));
            for (int tick = 1; tick <= 2; tick++) {
                model.clock.tick();
                assertFalse(model.batch.collect(model.clock), "tick " + tick);
            }
        }
    }

    static final class HandedBack implements Runnable {
        @Override
        public void run() {
            SpriteScene scene = SpriteScene.everyKind();
            SpriteScene other = SpriteScene.everyKind();
            List<AnimatedSprite> sprites = other.read();
            SpriteClock clock = new SpriteClock(new SpriteLayout(sprites));
            for (int tick = 0; tick < 123; tick++) {
                scene.tick();
                clock.tick();
            }
            try {
                VanillaTickers vanilla = new VanillaTickers();
                for (int i = 0; i < sprites.size(); i++) {
                    vanilla.handBack(sprites.get(i), clock.entry(i), clock.elapsed(i));
                }
            } catch (ReflectiveOperationException failure) {
                throw new AssertionError(failure);
            }
            Model model = new Model(other, other.read());
            model.update();
            model.compare(scene, "read again");
            // the longest time any frame is shown for, so that every sprite has been uploaded since
            for (int tick = 0; tick < 300; tick++) {
                scene.tick();
                other.tick();
            }
            for (int level = 0; level < SpriteScene.LEVELS; level++) {
                assertArrayEquals(scene.texels[level], other.texels[level], "level " + level);
            }
        }
    }

    /** The GPU's part: the buffer, the shader and the copies to the atlas. */
    static final class Model {
        final SpriteLayout layout;
        final SpriteClock clock;
        final SpriteBatch batch;
        private final int across;
        private final int[] words;
        private final int[][] atlas;
        /** The atlas texels of the batch so far, by level. */
        private final Set<Long> written = new HashSet<>();

        Model(SpriteScene scene, List<AnimatedSprite> sprites) {
            layout = new SpriteLayout(sprites);
            clock = new SpriteClock(layout);
            batch = new SpriteBatch(layout);
            across = scene.size;
            atlas = scene.scribbled(sprites);
            words = new int[layout.jobs + layout.jobWords];
            var filled = MemoryUtil.memAllocInt(layout.jobs);
            layout.fill(MemoryUtil.memAddress(filled));
            filled.get(0, words, 0, layout.jobs);
            MemoryUtil.memFree(filled);
        }

        void update() {
            if (!batch.collect(clock)) return;
            ByteBuffer jobs = batch.jobs();
            jobs.asIntBuffer().get(words, layout.jobs, jobs.remaining() / Integer.BYTES);
            written.clear();
            for (int group = 0; group < words[words[0]]; group++) runGroup(group);
        }

        /** {@link SpriteShader}'s work for one group. */
        private void runGroup(int group) {
            int jobs = words[0];
            int tile = jobs + SpriteShader.HEADER_WORDS + words[jobs + 1] * SpriteShader.JOB_WORDS
                    + group * SpriteShader.TILE_WORDS;
            int job = jobs + SpriteShader.HEADER_WORDS + words[tile] * SpriteShader.JOB_WORDS;
            int level = words[tile + 1] >>> 32 - SpriteShader.LEVEL_BITS;
            int number = words[tile + 1] << SpriteShader.LEVEL_BITS >>> SpriteShader.LEVEL_BITS;
            int width = words[job + 6] & 0xFFFF;
            int height = words[job + 6] >>> 16;
            int offset = 0;
            for (int above = 0; above < level; above++) offset += (width >> above) * (height >> above);
            int across = Math.ceilDiv(width >> level, SpriteShader.TILE);
            for (int i = 0; i < SpriteShader.TILE * SpriteShader.TILE; i++) {
                int x = number % across * SpriteShader.TILE + i % SpriteShader.TILE;
                int y = number / across * SpriteShader.TILE + i / SpriteShader.TILE;
                if (x >= width >> level || y >= height >> level) continue;
                int at = ((words[job + 5] >>> 16 >> level) + y) * (this.across >> level)
                        + ((words[job + 5] & 0xFFFF) >> level) + x;
                assertTrue(written.add((long) level << 32 | at), "written twice, in no set order");
                atlas[level][at] = shown(job, offset + y * (width >> level) + x);
            }
        }

        private int shown(int job, int offset) {
            int current = words[words[job] + offset];
            if (words[job + 2] == 0) return current;
            int next = words[words[job + 1] + offset];
            int mixed = current & 0xFF000000;
            for (int shift = 0; shift < 24; shift += 8) {
                mixed |= SpriteShaderTest.blend(current >>> shift & 255, next >>> shift & 255, words[job + 2],
                        words[job + 3], words, words[job + 4]) << shift;
            }
            return mixed;
        }

        void compare(SpriteScene scene, String when) {
            for (int level = 0; level < SpriteScene.LEVELS; level++) {
                assertArrayEquals(scene.texels[level], atlas[level], when + ", level " + level);
            }
        }
    }
}
