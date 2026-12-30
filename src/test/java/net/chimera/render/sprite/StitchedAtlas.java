// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import net.vulkanmod.gl.GlTexture;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.lwjgl.system.MemoryUtil;

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.util.List;

/** The game's own atlas, which VulkanMod makes the image of and Chimera's mixins are in. */
final class StitchedAtlas {
    final TextureAtlas atlas;
    /** What the mixin adds to it. */
    final AtlasAnimations animations;

    StitchedAtlas(ResourceLocation location) {
        atlas = new TextureAtlas(location);
        animations = (AtlasAnimations) field(AtlasAnimations.class);
    }

    /** The tickers the last upload made, in no set order. */
    @SuppressWarnings("unchecked")
    List<TextureAtlasSprite.Ticker> tickers() {
        try {
            Field field = TextureAtlas.class.getDeclaredField("animatedTextures");
            field.setAccessible(true);
            return (List<TextureAtlasSprite.Ticker>) field.get(atlas);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    private Object field(Class<?> type) {
        try {
            for (Field field : TextureAtlas.class.getDeclaredFields()) {
                if (field.getType() != type) continue;
                field.setAccessible(true);
                return field.get(atlas);
            }
            throw new AssertionError("no " + type + " in the atlas");
        } catch (IllegalAccessException failure) {
            throw new AssertionError(failure);
        }
    }

    VulkanImage image() {
        return GlTexture.getTexture(atlas.getId()).getVulkanImage();
    }

    /** An image as VulkanMod makes one for an atlas, that nothing but uploads can write. */
    static VulkanImage plain(SpriteScene scene) {
        return new VulkanImage.Builder(scene.size, scene.size).setMipLevels(scene.levels).createVulkanImage();
    }

    /** An upload of its own, outside any recording, as a mod makes one. */
    static void upload(VulkanImage image, int x, int y, int width, int height, int[] texels) {
        ByteBuffer bytes = MemoryUtil.memAlloc(texels.length * Integer.BYTES);
        bytes.asIntBuffer().put(texels);
        image.uploadSubTextureAsync(0, width, height, x, y, 0, 0, width, bytes);
        MemoryUtil.memFree(bytes);
    }
}
