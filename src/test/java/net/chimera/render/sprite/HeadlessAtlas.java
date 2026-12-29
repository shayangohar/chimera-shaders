// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.ResourceLocation;
import net.vulkanmod.gl.GlTexture;
import net.vulkanmod.vulkan.texture.VTextureSelector;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.lwjgl.system.MemoryUtil;
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.util.List;

import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_STORAGE_BIT;

/** The game's TextureAtlas with Chimera's mixin, over an image of VulkanMod's; nothing here asks OpenGL. */
final class HeadlessAtlas extends TextureAtlas {
    /** The one the mixin adds. */
    AtlasAnimations animations;

    private HeadlessAtlas() {
        super(null);
    }

    static HeadlessAtlas create() {
        try {
            Field unsafe = Unsafe.class.getDeclaredField("theUnsafe");
            unsafe.setAccessible(true);
            // the constructor asks OpenGL for the largest texture
            var atlas = (HeadlessAtlas) ((Unsafe) unsafe.get(null)).allocateInstance(HeadlessAtlas.class);
            atlas.set(TextureAtlas.class, "location", ResourceLocation.withDefaultNamespace("test"));
            atlas.set(AbstractTexture.class, "id", GlTexture.genTextureId());
            atlas.animations = new AtlasAnimations();
            for (Field field : TextureAtlas.class.getDeclaredFields()) {
                if (field.getType() == AtlasAnimations.class) atlas.set(field, atlas.animations);
            }
            return atlas;
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    private void set(Class<?> owner, String name, Object value) throws ReflectiveOperationException {
        set(owner.getDeclaredField(name), value);
    }

    private void set(Field field, Object value) throws ReflectiveOperationException {
        field.setAccessible(true);
        field.set(this, value);
    }

    /** What an upload of {@code scene} leaves the atlas with. */
    void stitch(SpriteScene scene, VulkanImage image) {
        try {
            GlTexture.setVulkanImage(getId(), image);
            set(TextureAtlas.class, "sprites", List.copyOf(scene.contents));
            set(TextureAtlas.class, "animatedTextures", List.copyOf(scene.tickers));
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    @Override
    public void bind() {
        VTextureSelector.bindTexture(0, image());
    }

    VulkanImage image() {
        return GlTexture.getTexture(getId()).getVulkanImage();
    }

    /**
     * The image of an atlas with the scene's sprites, not yet uploaded. {@code hooked}, a shader may write it if
     * AtlasStorage asks, as ChimeraAtlasStorageMixin makes it.
     */
    static VulkanImage image(SpriteScene scene, boolean hooked) {
        VulkanImage[] made = new VulkanImage[1];
        AtlasStorage.prepare(scene.stitched(), () -> {
            var builder = new VulkanImage.Builder(scene.size, scene.size).setMipLevels(SpriteScene.LEVELS);
            if (hooked && AtlasStorage.preparing()) builder.addUsage(VK_IMAGE_USAGE_STORAGE_BIT).setLevelViews(true);
            made[0] = builder.createVulkanImage();
        });
        return made[0];
    }

    /** The same with the scene's texels, uploaded as VulkanMod uploads a texture. */
    static VulkanImage uploaded(SpriteScene scene, boolean hooked) {
        VulkanImage image = image(scene, hooked);
        for (int level = 0; level < SpriteScene.LEVELS; level++) {
            int across = scene.size >> level;
            upload(image, level, 0, 0, across, across, scene.texels[level]);
        }
        return image;
    }

    /** An upload of its own, outside any recording, as a mod makes one. */
    static void upload(VulkanImage image, int level, int x, int y, int width, int height, int[] texels) {
        ByteBuffer bytes = MemoryUtil.memAlloc(texels.length * Integer.BYTES);
        bytes.asIntBuffer().put(texels);
        image.uploadSubTextureAsync(level, width, height, x, y, 0, 0, width, bytes);
        MemoryUtil.memFree(bytes);
    }
}
