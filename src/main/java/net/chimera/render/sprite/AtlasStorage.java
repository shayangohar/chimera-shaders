// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import net.chimera.render.AllocationScope;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.resources.ResourceLocation;
import net.vulkanmod.gl.GlTexture;
import net.vulkanmod.vulkan.device.DeviceManager;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkImageFormatProperties;

import static org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_TILING_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_TYPE_2D;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_SAMPLED_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_STORAGE_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_TRANSFER_DST_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;
import static org.lwjgl.vulkan.VK10.vkGetPhysicalDeviceImageFormatProperties;

/**
 * Makes an atlas's image one that shaders can write, a view for each level included, if it has animations for them
 * and the device can. Any other atlas gets the image it always had, and its animations stay on the CPU. With
 * {@link #dropShort}, every stitch makes a new image, so an atlas that gains its first animation in a resource reload
 * gets one for it then.
 */
public final class AtlasStorage {
    private static final AllocationScope<Boolean> PREPARING = new AllocationScope<>();
    /** VulkanMod's own usage of a texture, and a shader's. */
    private static final int USAGE = VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT
            | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_STORAGE_BIT;

    private AtlasStorage() {}

    /** Runs {@code create}, which makes the image of the stitched atlas {@code location}, texture {@code id}. */
    public static void prepare(ResourceLocation location, int id, SpriteLoader.Preparations stitched,
            Runnable create) {
        int levels = stitched.mipLevel() + 1;
        dropShort(id, levels);
        if (animated(location, stitched) && supported(stitched.width(), stitched.height(), levels)) {
            PREPARING.run(Boolean.TRUE, create);
        } else {
            create.run();
        }
    }

    /**
     * Frees an image with another count of levels than the atlas is to have. VulkanMod compares that count with the
     * number of the highest level, one less. So when Mipmap Levels goes up by one it keeps the old image, a level
     * short, and uploads into a level that isn't there.
     */
    private static void dropShort(int id, int levels) {
        GlTexture texture = GlTexture.getTexture(id);
        VulkanImage image = texture == null ? null : texture.getVulkanImage();
        if (image == null || image.mipLevels == levels) return;
        image.free();
        texture.setVulkanImage(null);
    }

    /** Whether the image being made now is such an atlas's. */
    public static boolean preparing() {
        return PREPARING.current() != null;
    }

    private static boolean animated(ResourceLocation location, SpriteLoader.Preparations stitched) {
        if (VanillaTickers.refusal(location) != null) return false;
        VanillaTickers vanilla = VanillaTickers.get();
        return stitched.regions().values().stream().anyMatch(sprite -> vanilla.animates(sprite.contents()));
    }

    static boolean supported(int width, int height, int levels) {
        int images = DeviceManager.deviceProperties.limits().maxPerStageDescriptorStorageImages();
        if (levels > 1 << SpriteShader.LEVEL_BITS || Integer.compareUnsigned(levels, images) > 0) return false;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageFormatProperties limits = VkImageFormatProperties.calloc(stack);
            return vkGetPhysicalDeviceImageFormatProperties(DeviceManager.physicalDevice, VK_FORMAT_R8G8B8A8_UNORM,
                    VK_IMAGE_TYPE_2D, VK_IMAGE_TILING_OPTIMAL, USAGE, 0, limits) == VK_SUCCESS
                    && limits.maxExtent().width() >= width && limits.maxExtent().height() >= height
                    && limits.maxMipLevels() >= levels;
        }
    }

    static boolean writable(VulkanImage image) {
        return image.format == VK_FORMAT_R8G8B8A8_UNORM && (image.getUsage() & VK_IMAGE_USAGE_STORAGE_BIT) != 0
                && image.getLevelImageViews() != null;
    }

    /** Why an image with animations isn't {@link #writable}. */
    static String refusal(VulkanImage image) {
        return supported(image.width, image.height, image.mipLevels) ? "its image was made another way"
                : "the device can't write to an image like it";
    }
}
