// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import net.chimera.testing.HeadlessHost;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;
import net.vulkanmod.vulkan.texture.VulkanImage;

import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An atlas with Chimera's mixins beside an image that the game's tickers write through VulkanMod, and a third in
 * memory that says what each frame's shaders should see.
 */
final class AtlasPair {
    final HeadlessHost host;
    final StitchedAtlas mine;
    SpriteScene scene;
    SpriteScene expected;
    SpriteScene model;
    /** Sprites of the scene the game's tickers keep. */
    int onCpu;
    /** Whether each frame's shaders read the atlas; VulkanMod readies its uploads for fragment shaders alone. */
    boolean read = true;
    Runnable afterTicks = () -> {};
    private VulkanImage reference;
    private AtlasReader reader;
    /** The atlas as stitched, for the texels no sprite covers. */
    int[][] around;

    AtlasPair(HeadlessHost host, Supplier<SpriteScene> scenes) {
        this(host, InventoryMenu.BLOCK_ATLAS, scenes);
    }

    AtlasPair(HeadlessHost host, ResourceLocation location, Supplier<SpriteScene> scenes) {
        this.host = host;
        mine = new StitchedAtlas(location);
        stitch(scenes);
    }

    /** The game's upload of new sprites, into the atlas in use if there is one. */
    void stitch(Supplier<SpriteScene> scenes) {
        if (reference != null) {
            closeReader();
            reference.free();
        }
        scene = scenes.get();
        expected = scenes.get();
        model = scenes.get();
        reference = StitchedAtlas.plain(expected);
        host.beginFrame();
        host.uploadTick(() -> mine.atlas.upload(scene.stitched()));
        host.uploadTick(() -> expected.stitch(reference));
        host.endFrame();
        assertEquals(scene.levels, mine.image().mipLevels);
        around = host.read(mine.image());
        reader = new AtlasReader(host, mine.image());
    }

    private void closeReader() {
        reader.close();
        assertTrue(!read || reader.reads > 0, "nothing was read");
    }

    void end() {
        closeReader();
        reference.free();
        mine.image().free();
        mine.atlas.clearTextureData();
        host.assertValid();
    }

    void frame(int ticks) {
        host.beginFrame();
        reader.check();
        for (int tick = 1; tick <= ticks; tick++) {
            host.uploadTick(() -> expected.tick(reference));
            model.tick();
            if (tick < ticks) host.earlierTick(mine.atlas::cycleAnimationFrames);
        }
        host.uploadTick(mine.atlas::cycleAnimationFrames);
        assertEquals(scene.tickers.size() - onCpu, mine.animations.count(), "sprites the GPU animates");
        afterTicks.run();
        if (read) {
            int[][] seen = model.within(around, model.texels);
            host.uploadTick(() -> reader.read(seen));
        }
        host.endFrame();
    }

    void frames(int count) {
        for (int frame = 0; frame < count; frame++) frame(1);
    }

    VulkanImage[] images() {
        return new VulkanImage[] {reference, mine.image()};
    }

    void compare(String when) {
        int[][] wanted = expected.within(around, host.read(reference));
        int[][] found = host.read(mine.image());
        for (int level = 0; level < scene.levels; level++) {
            assertArrayEquals(wanted[level], found[level], when + ", level " + level);
        }
    }
}
