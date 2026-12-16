// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.vulkanmod.vulkan.texture.SamplerManager;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.opengl.GL11.GL_LEQUAL;
import static org.lwjgl.opengl.GL11.GL_LINEAR;
import static org.lwjgl.opengl.GL12.GL_CLAMP_TO_EDGE;
import static org.lwjgl.opengl.GL14.GL_COMPARE_R_TO_TEXTURE;

/** Each slot keeps its own image and sampler, and only a shadow sampler type gets the compare sampler. */
final class TextureBindingStateTest {
    @Test
    void slotBindings() {
        ChimeraTextureBindingState.BindingStore<Object> state = new ChimeraTextureBindingState.BindingStore<>();
        Object atlas = new Object();
        Object lightmap = new Object();
        Object packTexture = new Object();

        state.bind(0, atlas, 101L);
        state.bind(2, lightmap, 202L);
        state.bind(14, packTexture, 505L);
        assertEquals(101L, state.sampler(0, atlas), "terrain sampler");
        assertEquals(505L, state.sampler(14, packTexture), "pack resource sampler");
        assertEquals(0L, state.sampler(0, lightmap), "an image took another's sampler");

        state.bind(2, null, 0L);
        assertEquals(0L, state.sampler(2, lightmap));
        assertEquals(101L, state.sampler(0, atlas), "clearing one slot touched another");

        state.reset();
        assertEquals(0L, state.sampler(0, atlas), "cleanup left a pack binding active");
        assertEquals(0L, state.sampler(14, packTexture), "cleanup left a pack binding active");
        assertEquals(0L, state.sampler(-1, atlas), "a host descriptor without a unit");
        assertEquals(0L, state.sampler(1000, atlas), "a host unit past Chimera's slots");
    }

    @Test
    void shadowCompareSampler() {
        // sampler2DShadow lookups on the converted shadow image need a compare sampler; a program that
        // declares the same texture as sampler2D keeps the image's non-compare sampler
        assertTrue(PackShadowDepth.requiresCompareSampler("sampler2DShadow"),
                "sampler2DShadow did not request the compare sampler");
        assertTrue(!PackShadowDepth.requiresCompareSampler("sampler2D"),
                "plain sampler2D requested the compare sampler");
        assertTrue(!PackShadowDepth.requiresCompareSampler(null),
                "undeclared sampler type requested the compare sampler");
        SamplerManager.SamplerKey compare = ChimeraSamplers.depthCompareKey();
        assertEquals(GL_COMPARE_R_TO_TEXTURE, compare.compareMode(), "shadow sampler is not compare-enabled");
        assertEquals(GL_LEQUAL, compare.compareFunc(), "shadow sampler comparison operator");
        assertEquals(GL_CLAMP_TO_EDGE, compare.wrapS(), "shadow sampler wrap");
        assertEquals(GL_LINEAR, compare.minFilter(), "shadow sampler min filter");
    }
}
