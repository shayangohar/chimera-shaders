// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.vulkanmod.vulkan.texture.VTextureSelector;
import net.vulkanmod.vulkan.texture.VulkanImage;

/**
 * The albedo image and sampler profile for one material program draw, captured once so an entity batch cannot
 * leak its sampler into the next terrain draw.
 */
public record DrawMaterialContext(VulkanImage albedo, SamplerProfile profile) {
    public DrawMaterialContext {
        if (albedo != null && profile == null) {
            throw new IllegalArgumentException("MATERIAL_CONTEXT_PROFILE_MISSING");
        }
    }

    /** The albedo and the sampler its texture parameters chose, at OpenGL's mip bias. */
    public static DrawMaterialContext of(VulkanImage albedo) {
        return albedo == null ? new DrawMaterialContext(null, null)
                : new DrawMaterialContext(albedo, SamplerProfile.of(albedo).asGl(albedo));
    }

    /** For callers with no captured context: the image in slot 0 now. */
    public static DrawMaterialContext captureLive() {
        return of(VTextureSelector.getImage(0));
    }
}
