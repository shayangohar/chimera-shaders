// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.minecraft.client.renderer.texture.AbstractTexture;
import net.vulkanmod.gl.GlTexture;
import net.vulkanmod.vulkan.texture.VTextureSelector;
import net.vulkanmod.vulkan.texture.VulkanImage;

/** The Vulkan images behind Minecraft's textures, which VulkanMod keeps under their OpenGL names. */
public final class ChimeraTextures {
    private ChimeraTextures() {}

    /** The image a texture uploaded to, or null when it has none (not uploaded yet, or closed). */
    public static VulkanImage image(AbstractTexture texture) {
        GlTexture gl = texture == null ? null : GlTexture.getTexture(texture.getId());
        return gl == null ? null : gl.getVulkanImage();
    }

    /** The image behind one of the game's texture ids; white where the game has none yet. */
    public static VulkanImage imageOrWhite(int textureId) {
        GlTexture gl = GlTexture.getTexture(textureId);
        VulkanImage image = gl == null ? null : gl.getVulkanImage();
        return image == null ? VTextureSelector.getWhiteTexture() : image;
    }

    /**
     * Records {@code upload} into one submitted batch that leaves the texture shader-readable, as VulkanMod's
     * sprite ticks do. Alone, the upload and the later layout change each add a fence the next submit waits on.
     */
    public static void uploadInBatch(AbstractTexture texture, Runnable upload) {
        VulkanImage image = image(texture);
        if (image == null) {
            upload.run();
        } else {
            uploadInBatch(image, upload);
        }
    }

    public static void uploadInBatch(VulkanImage image, Runnable upload) {
        TextureUploadBatch<VulkanImage> batch = new TextureUploadBatch<>(TextureUploadBatch.GRAPHICS_QUEUE);
        batch.open();
        try {
            batch.beforeUpload(image);
            upload.run();
        } finally {
            batch.close();
        }
    }
}
