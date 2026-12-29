// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import net.chimera.render.AllocationScope;
import net.minecraft.client.renderer.texture.SpriteLoader;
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
 * and the device can. Any other atlas gets the image it always had, and its animations stay on the CPU. Every stitch
 * makes a new image, so an atlas that gains its first animation in a resource reload gets one then.
 */
public final class AtlasStorage {
    private static final AllocationScope<Boolean> PREPARING = new AllocationScope<>();
    /** VulkanMod's own usage of a texture, and a shader's. */
    private static final int USAGE = VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT
            | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_STORAGE_BIT;

    private AtlasStorage() {}

    /** Runs {@code create}, which makes the image of the atlas {@code stitched}. */
    public static void prepare(SpriteLoader.Preparations stitched, Runnable create) {
        if (animated(stitched) && supported(stitched.width(), stitched.height(), stitched.mipLevel() + 1)) {
            PREPARING.run(Boolean.TRUE, create);
        } else {
            create.run();
        }
    }

    /** Whether the image being made now is such an atlas's. */
    public static boolean preparing() {
        return PREPARING.current() != null;
    }

    static boolean animated(SpriteLoader.Preparations stitched) {
        VanillaTickers vanilla = VanillaTickers.get();
        return vanilla != null && stitched.regions().values().stream()
                .anyMatch(sprite -> vanilla.animates(sprite.contents()));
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
}
