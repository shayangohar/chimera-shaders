// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.vulkanmod.vulkan.texture.SamplerManager;
import net.vulkanmod.vulkan.texture.VulkanImage;

import static org.lwjgl.opengl.GL11.GL_LEQUAL;
import static org.lwjgl.opengl.GL11.GL_LINEAR;
import static org.lwjgl.opengl.GL11.GL_LINEAR_MIPMAP_LINEAR;
import static org.lwjgl.opengl.GL11.GL_LINEAR_MIPMAP_NEAREST;
import static org.lwjgl.opengl.GL11.GL_NEAREST;
import static org.lwjgl.opengl.GL11.GL_NEAREST_MIPMAP_LINEAR;
import static org.lwjgl.opengl.GL11.GL_NEAREST_MIPMAP_NEAREST;
import static org.lwjgl.opengl.GL11.GL_NONE;
import static org.lwjgl.opengl.GL11.GL_REPEAT;
import static org.lwjgl.opengl.GL12.GL_CLAMP_TO_EDGE;

/**
 * The sampler a draw samples an image with and, when known, VulkanMod's OpenGL-style key for it; with a null
 * key the sampler is used as is.
 */
public record SamplerProfile(long id, SamplerManager.SamplerKey key) {
    /** The LOD bias VulkanMod gives every mipmapped sampler it builds from flags (MIP_BIAS). */
    static final float HOST_MIP_BIAS = -0.5F;

    public static SamplerProfile ofId(long id) {
        return new SamplerProfile(id, null);
    }

    /** The profile of an image's own sampler, read back from VulkanMod's sampler caches. */
    public static SamplerProfile of(VulkanImage image) {
        return KnownSamplers.host().profile(image.getSampler());
    }

    /**
     * This profile as OpenGL samples {@code image} under Iris: a flag-built sampler drops {@link #HOST_MIP_BIAS},
     * which Vulkan also adds to textureLod, and clamps where vanilla asked (EdgeClampedImages).
     */
    public SamplerProfile asGl(VulkanImage image) {
        SamplerProfile gl = KnownSamplers.host().asGl(id, EdgeClampedImages.contains(image));
        return gl == null ? this : gl;
    }

    /**
     * This profile's sampling, clamped to the base level when {@code baseLevelOnly}; null when the key is
     * unknown. A {@code nearest} map reads the nearest texel of the nearest level, as Iris samples a labPBR
     * specular map, since its class values must not blend between levels.
     */
    public SamplerManager.SamplerKey derive(boolean nearest, boolean baseLevelOnly) {
        if (key == null) return null;
        int min = nearest ? nearestOf(key.minFilter()) : key.minFilter();
        int mag = nearest ? GL_NEAREST : key.magFilter();
        float maxLod = baseLevelOnly ? 0.0F : key.maxLod();
        return new SamplerManager.SamplerKey(min, mag, key.wrapS(), key.wrapT(), key.wrapR(),
                Math.min(key.minLod(), maxLod), maxLod, key.lodBias(), key.compareMode(), key.compareFunc());
    }

    static int nearestOf(int minFilter) {
        boolean mipmapped = minFilter == GL_NEAREST_MIPMAP_NEAREST || minFilter == GL_LINEAR_MIPMAP_NEAREST
                || minFilter == GL_NEAREST_MIPMAP_LINEAR || minFilter == GL_LINEAR_MIPMAP_LINEAR;
        return mipmapped ? GL_NEAREST_MIPMAP_NEAREST : GL_NEAREST;
    }

    /**
     * The key of the flag sampler {@code packed} (see legacyKey) at bias 0, clamped to the edge when
     * {@code clampToEdge}; null when that changes nothing or the sampler has no OpenGL form.
     */
    static SamplerManager.SamplerKey glKey(int packed, boolean clampToEdge) {
        SamplerManager.SamplerKey host = packed < 0 ? null : legacyKey((short) packed);
        if (host == null) return null;
        int wrap = clampToEdge ? GL_CLAMP_TO_EDGE : host.wrapS();
        if (host.lodBias() == 0.0F && wrap == host.wrapS()) return null;
        return new SamplerManager.SamplerKey(host.minFilter(), host.magFilter(), wrap, wrap, wrap,
                host.minLod(), host.maxLod(), 0.0F, host.compareMode(), host.compareFunc());
    }

    /**
     * The OpenGL-style key of a texture sampler VulkanMod built from flags, with the flags in the low byte of
     * {@code packed} and the mip ceiling in the high byte; mipmapped samplers carry {@link #HOST_MIP_BIAS}.
     * A min/max reduction sampler has no OpenGL form and returns null.
     */
    static SamplerManager.SamplerKey legacyKey(short packed) {
        int flags = packed & 0xFF;
        if ((flags & ~(SamplerManager.LINEAR_FILTERING_BIT | SamplerManager.CLAMP_BIT
                | SamplerManager.USE_MIPMAPS_BIT | SamplerManager.MIPMAP_LINEAR_FILTERING_BIT)) != 0) return null;
        boolean linear = (flags & SamplerManager.LINEAR_FILTERING_BIT) != 0;
        boolean mipmaps = (flags & SamplerManager.USE_MIPMAPS_BIT) != 0;
        boolean mipLinear = (flags & SamplerManager.MIPMAP_LINEAR_FILTERING_BIT) != 0;
        int mag = linear ? GL_LINEAR : GL_NEAREST;
        int min = !mipmaps ? mag
                : linear ? (mipLinear ? GL_LINEAR_MIPMAP_LINEAR : GL_LINEAR_MIPMAP_NEAREST)
                : (mipLinear ? GL_NEAREST_MIPMAP_LINEAR : GL_NEAREST_MIPMAP_NEAREST);
        int wrap = (flags & SamplerManager.CLAMP_BIT) != 0 ? GL_CLAMP_TO_EDGE : GL_REPEAT;
        float maxLod = mipmaps ? (packed >> 8) & 0xFF : 0.0F;
        return new SamplerManager.SamplerKey(min, mag, wrap, wrap, wrap, 0.0F, maxLod,
                mipmaps ? HOST_MIP_BIAS : 0.0F, GL_NONE, GL_LEQUAL);
    }
}
