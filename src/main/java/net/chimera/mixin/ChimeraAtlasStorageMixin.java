// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.render.sprite.AtlasStorage;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_STORAGE_BIT;

/** Lets shaders write the image {@link AtlasStorage} asks for. */
@Mixin(value = VulkanImage.Builder.class, remap = false)
public abstract class ChimeraAtlasStorageMixin {
    @Inject(method = "createVulkanImage", at = @At("HEAD"))
    private void chimera$writableAtlas(CallbackInfoReturnable<VulkanImage> info) {
        if (!AtlasStorage.preparing()) return;
        ((VulkanImage.Builder) (Object) this).addUsage(VK_IMAGE_USAGE_STORAGE_BIT).setLevelViews(true);
    }
}
