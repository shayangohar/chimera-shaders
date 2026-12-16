// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.ChimeraMod;
import net.chimera.shaderpack.SelectorNamespace;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.slf4j.Logger;

import java.util.Arrays;
import java.util.function.UnaryOperator;

/**
 * Pack sampler overrides per selector slot. The host owns an image and its sampler, so pack draws record an
 * override here instead of changing the image. Render thread only.
 */
public final class ChimeraTextureBindingState {
    private static final Logger LOGGER = ChimeraMod.LOGGER;
    private static final BindingStore<VulkanImage> STORE = new BindingStore<>();

    private static long loggedTerrainImage = Long.MIN_VALUE;

    private ChimeraTextureBindingState() {}

    /**
     * Binds selector slot 0 to the terrain atlas and the sampler its texture parameters chose, at
     * OpenGL's mip bias (SamplerProfile.asGl) or DLSS's (WorldMipBias).
     */
    public static void bindTerrainAtlas(VulkanImage image) {
        if (image == null) {
            clear(0);
            return;
        }
        bindTerrainAtlas(image, SamplerProfile.of(image).asGl(image), WorldMipBias::apply);
    }

    static void bindTerrainAtlas(VulkanImage image, SamplerProfile profile, UnaryOperator<SamplerProfile> bias) {
        SamplerProfile bound = bias.apply(profile);
        STORE.bind(0, image, bound.id());
        if (image.getId() != loggedTerrainImage) {
            loggedTerrainImage = image.getId();
            LOGGER.debug("[chimera] pack terrain binding: image={} sampler={} key={} atlasMipLevels={}",
                    image.getId(), bound.id(), bound.key(), image.mipLevels);
        }
    }

    /** An image and the sampler that overrides its own; 0 for none. */
    public record Snapshot(VulkanImage image, long samplerOverride) {}

    static Snapshot capture(int slot, VulkanImage image) {
        return new Snapshot(image, STORE.sampler(slot, image));
    }

    static void restore(int slot, Snapshot snapshot) {
        STORE.bind(slot, snapshot.image(), snapshot.samplerOverride());
    }

    public static void clear(int slot) {
        STORE.bind(slot, null, 0L);
    }

    /**
     * The sampler a descriptor reading selector {@code slot} binds with {@code image}: the pack's
     * override for that pair, else the host's {@code fallback}.
     */
    public static long samplerForDescriptor(int slot, VulkanImage image, long fallback) {
        long sampler = STORE.sampler(slot, image);
        return sampler == 0L ? fallback : sampler;
    }

    /** Clears every slot's override, at pack cleanup. */
    public static void reset() {
        STORE.reset();
        loggedTerrainImage = Long.MIN_VALUE;
    }

    /** Slot bindings matched by image identity, generic so tests can drive it without Vulkan images. */
    static final class BindingStore<I> {
        private final Object[] images = new Object[SelectorNamespace.LAST_RESERVED + 1];
        private final long[] samplers = new long[images.length];

        void bind(int slot, I image, long sampler) {
            images[slot] = sampler == 0L ? null : image;
            samplers[slot] = sampler;
        }

        /** The sampler {@code slot} binds {@code image} with; 0 when it holds another or none. */
        long sampler(int slot, I image) {
            return SelectorNamespace.isAddressable(slot) && images[slot] == image ? samplers[slot] : 0L;
        }

        void reset() {
            Arrays.fill(images, null);
            Arrays.fill(samplers, 0L);
        }
    }
}
