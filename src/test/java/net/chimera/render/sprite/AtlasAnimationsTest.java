// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import net.chimera.render.PackAtlasMipmaps;
import net.chimera.testing.HeadlessHost;
import net.chimera.testing.HeadlessVulkan;
import net.vulkanmod.vulkan.memory.MemoryManager;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The game's atlas with Chimera's mixins against VulkanMod's own path, on the GPU with VulkanMod's queue, memory and
 * frames in flight.
 */
class AtlasAnimationsTest {
    private static SpriteMixins mixins;
    private static Object host;

    @BeforeAll
    static void start() throws ReflectiveOperationException {
        HeadlessVulkan.assumeEnabled();
        mixins = new SpriteMixins();
        host = mixins.make(HeadlessHost.class, "Chimera animated textures test");
    }

    @AfterAll
    static void stop() throws Exception {
        if (host != null) ((AutoCloseable) host).close();
    }

    @Test
    void everyFrameShowsWhatTheGamesTickersShow() throws ReflectiveOperationException {
        mixins.run(EveryFrame.class, host);
    }

    @Test
    void spritesOfAModAnimateBesideTheOthers() throws ReflectiveOperationException {
        mixins.run(Beside.class, host);
    }

    @Test
    void aModsUploadsKeepTheirPlace() throws ReflectiveOperationException {
        mixins.run(ModUploads.class, host);
    }

    @Test
    void aPacksLevelsAreCopiedOnce() throws ReflectiveOperationException {
        mixins.run(PackLevels.class, host);
    }

    @Test
    void anotherMipmapLevelGetsAnImageForIt() throws ReflectiveOperationException {
        mixins.run(MipmapLevels.class, host);
    }

    @Test
    void anAtlasGainsItsFirstAnimationsInAReload() throws ReflectiveOperationException {
        mixins.run(GainsAnimations.class, host);
    }

    @Test
    void aStitchStartsAnewAndTheEndFreesEverything() throws ReflectiveOperationException {
        mixins.run(Stitches.class, host);
    }

    static final class EveryFrame implements Consumer<HeadlessHost> {
        @Override
        public void accept(HeadlessHost host) {
            AtlasPair pair = new AtlasPair(host, SpriteScene::everyKind);
            for (int frame = 0; frame < 150; frame++) {
                pair.frame(1 + frame % 3);
                // waiting for the GPU to compare would keep frames from overlapping
                if (frame % 50 == 49) pair.compare("frame " + frame);
            }
            pair.end();
        }
    }

    static final class Beside implements Consumer<HeadlessHost> {
        private static SpriteScene scene() {
            SpriteScene scene = SpriteScene.everyKind();
            scene.addModded(16, 64, "'frametime': 2");
            scene.addModded(16, 64, "'interpolate': true, 'frametime': 7");
            return scene;
        }

        @Override
        public void accept(HeadlessHost host) {
            AtlasPair pair = new AtlasPair(host, Beside::scene);
            pair.onCpu = 2;
            pair.read = false;
            for (int frame = 0; frame < 60; frame++) {
                // VulkanMod loses a frame change of the game's tickers on an earlier tick
                pair.frame(1);
                pair.compare("frame " + frame);
            }
            pair.end();
        }
    }

    static final class ModUploads implements Consumer<HeadlessHost> {
        @Override
        public void accept(HeadlessHost host) {
            AtlasPair pair = new AtlasPair(host, SpriteScene::everyKind);
            pair.read = false;
            for (int frame = 0; frame < 40; frame++) {
                int[] texels = new int[256];
                Arrays.fill(texels, 0x01020304 * frame);
                for (int row = 0; row < 16; row++) Arrays.fill(pair.around[0], (480 + row) * 512 + 480,
                        (480 + row) * 512 + 496, 0x01020304 * frame);
                pair.afterTicks = () -> StitchedAtlas.upload(pair.mine.image(), 480, 480, 16, 16, texels);
                pair.frame(1);
                // left in the layout of an upload, or made readable as for a draw
                if (frame % 3 == 0) pair.mine.image().readOnlyLayout();
                pair.compare("frame " + frame);
            }
            pair.end();
        }
    }

    static final class PackLevels implements Consumer<HeadlessHost> {
        @Override
        public void accept(HeadlessHost host) {
            AtlasPair pair = new AtlasPair(host, SpriteScene::everyKind);
            pair.read = false;
            PackAtlasMipmaps.noteAtlasUpload(pair.mine.atlas);
            pair.frames(10);
            for (boolean installed : new boolean[] {true, false}) {
                PackAtlasMipmaps.setPackInstalled(installed);
                swapWithin(pair);
                // until the game's tickers have uploaded every sprite again
                pair.frames(25);
                pair.compare(installed ? "a pack's levels" : "VulkanMod's levels");
            }
            // a stitch with a pack installed: VulkanMod's levels are about to go
            PackAtlasMipmaps.setPackInstalled(true);
            pair.stitch(SpriteScene::everyKind);
            PackAtlasMipmaps.noteAtlasUpload(pair.mine.atlas);
            assertTrue(PackAtlasMipmaps.swapDue(pair.mine.atlas));
            pair.onCpu = pair.scene.tickers.size();
            swapWithin(pair);
            assertFalse(PackAtlasMipmaps.swapDue(pair.mine.atlas));
            pair.onCpu = 0;
            pair.frame(1);
            PackAtlasMipmaps.setPackInstalled(false);
            swapWithin(pair);
            pair.end();
        }

        /** A frame that changes the levels where the game does, after its ticks. */
        private static void swapWithin(AtlasPair pair) {
            pair.afterTicks = () -> {
                PackAtlasMipmaps.reconcile();
                // the swap uploads every sprite's first frame
                pair.expected.takeLevels(pair.scene);
                pair.host.uploadTick(() -> pair.expected.stitch(pair.images()[0]));
            };
            pair.frame(1);
            pair.afterTicks = () -> {};
        }
    }

    static final class MipmapLevels implements Consumer<HeadlessHost> {
        @Override
        public void accept(HeadlessHost host) {
            AtlasPair pair = new AtlasPair(host, () -> SpriteScene.everyKind(4));
            pair.frames(5);
            for (int levels : new int[] {5, 4, 5}) {
                pair.stitch(() -> SpriteScene.everyKind(levels));
                pair.frames(20);
                pair.compare(levels + " levels");
            }
            pair.end();
        }
    }

    static final class GainsAnimations implements Consumer<HeadlessHost> {
        private static SpriteScene still() {
            SpriteScene scene = new SpriteScene(512);
            scene.add(16, 16, "");
            return scene;
        }

        @Override
        public void accept(HeadlessHost host) {
            AtlasPair pair = new AtlasPair(host, GainsAnimations::still);
            assertFalse(AtlasStorage.writable(pair.mine.image()), "nothing to write");
            pair.frames(3);
            pair.compare("still");
            pair.stitch(SpriteScene::everyKind);
            assertTrue(AtlasStorage.writable(pair.mine.image()));
            pair.frames(10);
            pair.compare("animated");
            pair.end();
        }
    }

    static final class Stitches implements Consumer<HeadlessHost> {
        @Override
        public void accept(HeadlessHost host) {
            for (int frame = 0; frame < 3; frame++) frame(host);
            int before = buffers();
            AtlasPair pair = new AtlasPair(host, SpriteScene::everyKind);
            for (int stitch = 0; stitch < 4; stitch++) {
                pair.frames(5);
                assertTrue(buffers() > before, "frames on the GPU");
                pair.compare("stitch " + stitch);
                pair.stitch(SpriteScene::everyKind);
            }
            pair.frame(1);
            pair.compare("last stitch");
            pair.end();
            for (int frame = 0; frame < 3; frame++) frame(host);
            assertEquals(before, buffers(), "buffers still held");
        }

        private static void frame(HeadlessHost host) {
            host.beginFrame();
            host.endFrame();
        }

        private static int buffers() {
            try {
                var held = MemoryManager.class.getDeclaredField("buffers");
                held.setAccessible(true);
                return ((Map<?, ?>) held.get(null)).size();
            } catch (ReflectiveOperationException failure) {
                throw new AssertionError(failure);
            }
        }
    }
}
