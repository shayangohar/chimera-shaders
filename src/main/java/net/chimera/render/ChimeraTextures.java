// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.minecraft.client.renderer.texture.AbstractTexture;
import net.vulkanmod.gl.GlTexture;
import net.vulkanmod.vulkan.texture.VulkanImage;

/** The Vulkan images behind Minecraft's textures, which VulkanMod keeps under their OpenGL names. */
public final class ChimeraTextures {
    private ChimeraTextures() {}

    /** The image a texture uploaded to, or null when it has none (not uploaded yet, or closed). */
    public static VulkanImage image(AbstractTexture texture) {
        GlTexture gl = texture == null ? null : GlTexture.getTexture(texture.getId());
        return gl == null ? null : gl.getVulkanImage();
    }

    /**
     * Records {@code upload} into one submitted batch that leaves the texture shader-readable, as VulkanMod's
     * sprite ticks do. Alone, the upload and the later layout change each add a fence the next submit waits on.
     */
    public static void uploadInBatch(AbstractTexture texture, Runnable upload) {
        VulkanImage image = image(texture);
        if (image == null) {
            upload.run();
            return;
        }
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
