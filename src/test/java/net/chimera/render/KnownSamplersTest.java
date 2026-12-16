// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import it.unimi.dsi.fastutil.shorts.Short2LongMap;
import it.unimi.dsi.fastutil.shorts.Short2LongOpenHashMap;
import net.vulkanmod.vulkan.texture.SamplerManager;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/** A remembered sampler answers as a search of VulkanMod's caches would, through every sampler it adds later. */
final class KnownSamplersTest {
    private static final short ATLAS = 4 << 8 | SamplerManager.LINEAR_FILTERING_BIT | SamplerManager.USE_MIPMAPS_BIT
            | SamplerManager.MIPMAP_LINEAR_FILTERING_BIT;
    private static final short NEAREST = 0;

    private final Short2LongMap flagged = new Short2LongOpenHashMap();
    private final Map<SamplerManager.SamplerKey, Long> keyed = new HashMap<>();
    private final KnownSamplers samplers = new KnownSamplers(flagged, keyed,
            key -> keyed.computeIfAbsent(key, added -> 100L + keyed.size()));

    @Test
    void aFlagSamplerBecomesItsOpenGlSampler() {
        flagged.put(ATLAS, 7L);
        SamplerProfile first = samplers.asGl(7L, false);
        assertEquals(SamplerProfile.glKey(ATLAS, false), first.key());
        assertEquals(keyed.get(first.key()), first.id());
        assertEquals(first, samplers.asGl(7L, false), "the second draw sampled otherwise");
        assertSame(samplers.asGl(7L, false), samplers.asGl(7L, false), "searched again");

        SamplerProfile clamped = samplers.asGl(7L, true);
        assertEquals(SamplerProfile.glKey(ATLAS, true), clamped.key(), "a clamped image shares the sampler");
        assertEquals(first, samplers.asGl(7L, false), "a clamped image changed the others'");
        assertNull(samplers.asGl(first.id(), false), "already as OpenGL samples");
    }

    @Test
    void anUnknownSamplerIsKeptUntilVulkanModAddsIt() {
        assertNull(samplers.asGl(9L, true));
        assertNull(samplers.asGl(0L, false));
        assertNull(samplers.profile(9L).key());
        assertEquals(9L, samplers.profile(9L).id());

        flagged.put(NEAREST, 9L);
        assertEquals(SamplerProfile.glKey(NEAREST, true), samplers.asGl(9L, true).key());
        assertNull(samplers.asGl(9L, false), "unmipped and repeating already");
        assertEquals(SamplerProfile.legacyKey(NEAREST), samplers.profile(9L).key());

        SamplerManager.SamplerKey depth = ChimeraSamplers.depthCompareKey();
        assertNull(samplers.profile(50L).key());
        keyed.put(depth, 50L);
        assertEquals(depth, samplers.profile(50L).key());
    }
}
