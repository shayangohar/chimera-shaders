// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import com.mojang.blaze3d.platform.NativeImage;
import net.chimera.testing.HeadlessHost;
import net.chimera.testing.HeadlessVulkan;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.vulkanmod.vulkan.memory.MemoryManager;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The game's atlas with Chimera's mixin beside one the game's tickers write through VulkanMod, both on the GPU with
 * VulkanMod's own queue, memory and frames in flight.
 */
class AtlasAnimationsTest {
    private static SpriteMixins mixins;
    private static HeadlessHost host;

    @BeforeAll
    static void start() throws ReflectiveOperationException {
        HeadlessVulkan.assumeEnabled();
        mixins = new SpriteMixins();
        host = new HeadlessHost("Chimera animated textures test");
    }

    @AfterAll
    static void stop() {
        if (host != null) host.close();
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
    void otherWritersOfTheAtlasKeepTheirPlace() throws ReflectiveOperationException {
        mixins.run(OtherWriters.class, host);
    }

    @Test
    void newLevelsAreTakenUpWhereTheAnimationsWere() throws ReflectiveOperationException {
        mixins.run(NewLevels.class, host);
    }

    @Test
    void anAtlasShadersCannotWriteStaysOnTheCpu() throws ReflectiveOperationException {
        mixins.run(NotWritable.class, host);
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
            Pair pair = new Pair(host, SpriteScene.everyKind(), SpriteScene.everyKind());
            for (int frame = 0; frame < 150; frame++) {
                pair.frame(1 + frame % 3);
                // some frames overlap on the GPU
                if (frame % 4 == 3) pair.compare("frame " + frame);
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
            Pair pair = new Pair(host, scene(), scene());
            pair.onCpu = 2;
            // VulkanMod leaves the atlas readable to fragment shaders alone after an upload
            pair.read = false;
            for (int frame = 0; frame < 60; frame++) {
                // VulkanMod loses a frame change of the game's tickers on an earlier tick
                pair.frame(1);
                pair.compare("frame " + frame);
            }
            pair.end();
        }
    }

    static final class OtherWriters implements Consumer<HeadlessHost> {
        @Override
        public void accept(HeadlessHost host) {
            Pair pair = new Pair(host, SpriteScene.everyKind(), SpriteScene.everyKind());
            pair.read = false;
            for (int frame = 0; frame < 60; frame++) {
                int[] texels = new int[256];
                Arrays.fill(texels, 0x01020304 * frame);
                pair.afterTicks = () -> {
                    // left in the layout of an upload, or made readable as for a draw
                    for (VulkanImage image : pair.images()) {
                        HeadlessAtlas.upload(image, 0, 480, 480, 16, 16, texels);
                    }
                };
                boolean firstFrames = frame % 7 == 6;
                if (firstFrames) {
                    // PackAtlasMipmaps
                    pair.afterTicks = () -> {
                        host.uploadTick(() -> pair.scene.stitch(pair.atlas.image()));
                        ((AnimatedAtlas) (TextureAtlas) pair.atlas).chimera$releaseAnimations();
                    };
                }
                pair.frame(1);
                if (frame % 3 == 0) for (VulkanImage image : pair.images()) image.readOnlyLayout();
                if (!firstFrames) pair.compare("frame " + frame);
            }
            pair.end();
        }
    }

    static final class NewLevels implements Consumer<HeadlessHost> {
        @Override
        public void accept(HeadlessHost host) {
            Pair pair = new Pair(host, SpriteScene.everyKind(), SpriteScene.everyKind());
            for (int frame = 0; frame < 10; frame++) pair.frame(1);
            invertLevels(pair.expected);
            invertLevels(pair.scene);
            ((AnimatedAtlas) (TextureAtlas) pair.atlas).chimera$releaseAnimations();
            // until the game's tickers have uploaded every sprite again
            for (int frame = 0; frame < 25; frame++) pair.frame(1);
            for (int frame = 0; frame < 20; frame++) {
                pair.frame(1);
                pair.compare("frame " + frame);
            }
            pair.end();
        }

        /** Other mip levels in the sprites' own images, as at a pack change. */
        private static void invertLevels(SpriteScene scene) {
            for (SpriteContents sprite : scene.contents) {
                for (int level = 1; level < sprite.byMipLevel.length; level++) {
                    NativeImage image = sprite.byMipLevel[level];
                    for (int y = 0; y < image.getHeight(); y++) {
                        for (int x = 0; x < image.getWidth(); x++) {
                            image.setPixelRGBA(x, y, ~image.getPixelRGBA(x, y));
                        }
                    }
                }
            }
        }
    }

    static final class NotWritable implements Consumer<HeadlessHost> {
        @Override
        public void accept(HeadlessHost host) {
            Pair pair = new Pair(host, SpriteScene.everyKind(), SpriteScene.everyKind(), false);
            pair.onCpu = pair.scene.tickers.size();
            pair.read = false;
            for (int frame = 0; frame < 30; frame++) {
                pair.frame(1);
                pair.compare("frame " + frame);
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
            Pair pair = new Pair(host, still(), still());
            assertFalse(AtlasStorage.writable(pair.atlas.image()), "nothing to write");
            pair.frame(1);
            pair.compare("still");
            pair.restitch();
            assertTrue(AtlasStorage.writable(pair.atlas.image()));
            for (int frame = 0; frame < 10; frame++) pair.frame(1);
            pair.compare("animated");
            pair.end();
        }
    }

    static final class Stitches implements Consumer<HeadlessHost> {
        @Override
        public void accept(HeadlessHost host) {
            for (int frame = 0; frame < 3; frame++) frame(host);
            int before = buffers();
            Pair pair = new Pair(host, SpriteScene.everyKind(), SpriteScene.everyKind());
            for (int stitch = 0; stitch < 4; stitch++) {
                for (int frame = 0; frame < 5; frame++) pair.frame(1);
                assertTrue(buffers() > before, "frames on the GPU");
                pair.compare("stitch " + stitch);
                pair.restitch();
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

    /** Two scenes alike: one on the game's path, one on Chimera's. */
    static final class Pair {
        final HeadlessHost host;
        final HeadlessAtlas atlas = HeadlessAtlas.create();
        private final boolean hooked;
        SpriteScene expected;
        SpriteScene scene;
        /** Sprites of the scene the game's tickers keep. */
        int onCpu;
        /** Whether each frame samples the atlas, with nothing but the batch's barriers to order the two. */
        boolean read = true;
        Runnable afterTicks = () -> {};
        private VulkanImage reference;
        private AtlasReader reader;

        Pair(HeadlessHost host, SpriteScene expected, SpriteScene scene) {
            this(host, expected, scene, true);
        }

        Pair(HeadlessHost host, SpriteScene expected, SpriteScene scene, boolean hooked) {
            this.host = host;
            this.hooked = hooked;
            stitch(expected, scene);
        }

        private void stitch(SpriteScene expected, SpriteScene scene) {
            this.expected = expected;
            this.scene = scene;
            reference = HeadlessAtlas.uploaded(expected, false);
            atlas.stitch(scene, HeadlessAtlas.uploaded(scene, hooked));
            for (VulkanImage image : images()) image.readOnlyLayout();
            reader = new AtlasReader(atlas.image());
        }

        VulkanImage[] images() {
            return new VulkanImage[] {reference, atlas.image()};
        }

        /** What TextureAtlas.upload does to an atlas in use. */
        void restitch() {
            end();
            stitch(SpriteScene.everyKind(), SpriteScene.everyKind());
        }

        void end() {
            reader.close();
            for (VulkanImage image : images()) image.free();
            atlas.clearTextureData();
        }

        void frame(int ticks) {
            host.beginFrame();
            for (int tick = 1; tick <= ticks; tick++) {
                host.uploadTick(() -> expected.tick(reference));
                if (tick < ticks) host.earlierTick(atlas::cycleAnimationFrames);
            }
            host.uploadTick(atlas::cycleAnimationFrames);
            assertEquals(scene.tickers.size() - onCpu, atlas.animations.count(), "sprites the GPU animates");
            afterTicks.run();
            if (read) host.uploadTick(reader::read);
            host.endFrame();
        }

        void compare(String when) {
            int[][] wanted = host.read(reference);
            int[][] found = host.read(atlas.image());
            for (int level = 0; level < SpriteScene.LEVELS; level++) {
                assertArrayEquals(wanted[level], found[level], when + ", level " + level);
            }
        }
    }
}
