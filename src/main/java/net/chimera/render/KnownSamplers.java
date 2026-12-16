// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.shorts.Short2LongMap;
import net.chimera.mixin.ChimeraSamplerManagerAccessor;
import net.vulkanmod.vulkan.texture.SamplerManager;

import java.util.Map;
import java.util.function.ToLongFunction;

/**
 * How each of VulkanMod's samplers samples, found in its caches once and then remembered by handle, since every draw
 * asks for every texture it reads. VulkanMod keeps its own for the session. Render thread only.
 */
final class KnownSamplers {
    private final Short2LongMap flagged;
    private final Map<SamplerManager.SamplerKey, Long> keyed;
    private final ToLongFunction<SamplerManager.SamplerKey> create;
    private final Long2ObjectOpenHashMap<SamplerProfile> own = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<SamplerProfile> gl = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<SamplerProfile> clamped = new Long2ObjectOpenHashMap<>();
    private int counted;

    /** VulkanMod's caches, held on first use: their accessor exists only in the game. */
    private static final class Host {
        static final KnownSamplers SAMPLERS = new KnownSamplers(ChimeraSamplerManagerAccessor.chimera$samplers(),
                ChimeraSamplerManagerAccessor.chimera$glSamplers(), SamplerManager::getTextureSampler);
    }

    /**
     * @param flagged texture samplers by their flags (low byte) and mip ceiling (high byte)
     * @param keyed samplers built from OpenGL parameters, which {@code create} adds to
     */
    KnownSamplers(Short2LongMap flagged, Map<SamplerManager.SamplerKey, Long> keyed,
            ToLongFunction<SamplerManager.SamplerKey> create) {
        this.flagged = flagged;
        this.keyed = keyed;
        this.create = create;
    }

    static KnownSamplers host() {
        return Host.SAMPLERS;
    }

    /** {@code sampler} with the key VulkanMod created it from; a null key when it is not one of its samplers. */
    SamplerProfile profile(long sampler) {
        forgetIfAdded();
        SamplerProfile known = own.get(sampler);
        if (known == null) {
            known = new SamplerProfile(sampler, find(sampler));
            own.put(sampler, known);
        }
        return known;
    }

    /** {@code sampler} as SamplerProfile.asGl changes it, clamped to the edge or not; null for one it keeps. */
    SamplerProfile asGl(long sampler, boolean clampToEdge) {
        forgetIfAdded();
        Long2ObjectOpenHashMap<SamplerProfile> seen = clampToEdge ? clamped : gl;
        SamplerProfile known = seen.get(sampler);
        if (known == null) {
            SamplerManager.SamplerKey key = SamplerProfile.glKey(flags(sampler), clampToEdge);
            known = key == null ? SamplerProfile.ofId(sampler) : new SamplerProfile(create.applyAsLong(key), key);
            seen.put(sampler, known);
        }
        return known.key() == null ? null : known;
    }

    /** A sampler VulkanMod adds may have the handle of a retired pack texture's, remembered as not VulkanMod's. */
    private void forgetIfAdded() {
        int count = flagged.size() + keyed.size();
        if (count == counted) return;
        counted = count;
        own.clear();
        gl.clear();
        clamped.clear();
    }

    private SamplerManager.SamplerKey find(long sampler) {
        if (sampler == 0L) return null;
        for (Map.Entry<SamplerManager.SamplerKey, Long> entry : keyed.entrySet()) {
            if (entry.getValue() == sampler) return entry.getKey();
        }
        int packed = flags(sampler);
        return packed < 0 ? null : SamplerProfile.legacyKey((short) packed);
    }

    /** The flags and mip ceiling VulkanMod built {@code sampler} from; -1 when it built it from none. */
    private int flags(long sampler) {
        if (sampler == 0L) return -1;
        for (Short2LongMap.Entry entry : flagged.short2LongEntrySet()) {
            if (entry.getLongValue() == sampler) return entry.getShortKey() & 0xFFFF;
        }
        return -1;
    }
}
