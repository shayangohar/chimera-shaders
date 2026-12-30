// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import net.chimera.testing.HeadlessHost;
import net.chimera.testing.HeadlessVulkan;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Beside Create Aeronautics, which pauses sprites of the interface, and a mod that only reads the counters. */
final class AeronauticsTickerTest {
    private static final String MIXIN =
            "dev.simulated_team.simulated.mixin.creative_tab_sections.SpriteContentsTickerMixin";
    private static final ResourceLocation GUI = ResourceLocation.withDefaultNamespace("textures/atlas/gui.png");
    private static SpriteMixins mixins;

    @BeforeAll
    static void applyMixins() throws ReflectiveOperationException {
        mixins = new SpriteMixins(MIXIN, "net.chimera.testing.hooks.TickerFrameAccessor");
    }

    @Test
    void onlyTheInterfaceStaysOnTheCpu() throws ReflectiveOperationException {
        mixins.run(Refusals.class);
    }

    @Test
    void aPausedSpriteStaysPausedAndTheBlocksAnimate() throws Exception {
        HeadlessVulkan.assumeEnabled();
        try (var host = (AutoCloseable) mixins.make(HeadlessHost.class, "Chimera beside Aeronautics")) {
            mixins.run(Paused.class, host);
        }
    }

    static final class Refusals implements Runnable {
        @Override
        public void run() {
            try {
                assertEquals(Set.of(MIXIN), new VanillaTickers().foreignMixins());
            } catch (ReflectiveOperationException failure) {
                throw new AssertionError(failure);
            }
            assertEquals(MIXIN, VanillaTickers.refusal(GUI));
            assertNull(VanillaTickers.refusal(InventoryMenu.BLOCK_ATLAS));
        }
    }

    static final class Paused implements Consumer<HeadlessHost> {
        @Override
        public void accept(HeadlessHost host) {
            AtlasPair blocks = new AtlasPair(host, SpriteScene::everyKind);
            blocks.frames(20);
            blocks.compare("blocks");
            blocks.end();
            AtlasPair gui = new AtlasPair(host, GUI, SpriteScene::everyKind);
            assertFalse(AtlasStorage.writable(gui.mine.image()));
            gui.onCpu = gui.scene.tickers.size();
            gui.read = false;
            gui.frames(5);
            // three ticks a frame, after the missing sprite and one with a frame a tick
            TextureAtlasSprite paused = gui.scene.sprites.get(2);
            pause(gui.mine.tickers(), paused);
            pause(gui.expected.tickers, paused);
            int[] before = place(host.read(gui.mine.image())[0], paused);
            int[] other = place(host.read(gui.mine.image())[0], gui.scene.sprites.get(1));
            gui.frames(4);
            assertArrayEquals(before, place(host.read(gui.mine.image())[0], paused), "paused");
            assertNotEquals(Arrays.hashCode(other), Arrays.hashCode(
                    place(host.read(gui.mine.image())[0], gui.scene.sprites.get(1))), "still playing");
            gui.compare("the interface");
            gui.end();
        }

        private static int[] place(int[] texels, TextureAtlasSprite sprite) {
            int[] place = new int[sprite.contents().width()];
            System.arraycopy(texels, sprite.getY() * 512 + sprite.getX(), place, 0, place.length);
            return place;
        }

        private static void pause(List<TextureAtlasSprite.Ticker> tickers, TextureAtlasSprite sprite) {
            try {
                for (TextureAtlasSprite.Ticker ticker : tickers) {
                    AnimatedSprite read = new VanillaTickers().read(ticker, SpriteScene.LEVELS);
                    if (read.x() != sprite.getX() || read.y() != sprite.getY()) continue;
                    var playing = read.ticker().getClass().getDeclaredMethod("simulated$setPlaying", boolean.class);
                    playing.setAccessible(true);
                    playing.invoke(read.ticker(), false);
                    return;
                }
                throw new AssertionError("no such sprite");
            } catch (ReflectiveOperationException failure) {
                throw new AssertionError(failure);
            }
        }
    }
}
