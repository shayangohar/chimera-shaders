// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.config.Upscaling;
import net.chimera.upscale.Upscale;
import net.chimera.upscale.UpscaleQuality;
import net.vulkanmod.vulkan.texture.SamplerManager;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.lwjgl.opengl.GL11.GL_LEQUAL;
import static org.lwjgl.opengl.GL11.GL_LINEAR;
import static org.lwjgl.opengl.GL11.GL_LINEAR_MIPMAP_LINEAR;
import static org.lwjgl.opengl.GL11.GL_NEAREST;
import static org.lwjgl.opengl.GL11.GL_NEAREST_MIPMAP_LINEAR;
import static org.lwjgl.opengl.GL11.GL_NONE;
import static org.lwjgl.opengl.GL11.GL_REPEAT;

/** World textures take NVIDIA's LOD bias while DLSS upscales: log2(render / output) - 1. */
final class WorldMipBiasTest {
    /** The block atlas as OpenGL samples it under Iris: four levels, no bias. */
    private static final SamplerManager.SamplerKey ATLAS = key(GL_NEAREST_MIPMAP_LINEAR, 0.0F, 4.0F, 0.0F);

    @AfterEach
    void off() {
        WorldMipBias.set(0.0F);
    }

    @Test
    void eachModeTakesNvidiasBias() {
        assertEquals(-1.0F, WorldMipBias.of(2560, 2560), "DLAA");
        assertEquals(-51 / 32.0F, WorldMipBias.of(1707, 2560), "Quality, -1.585");
        assertEquals(-57 / 32.0F, WorldMipBias.of(1485, 2560), "Balanced, -1.786");
        assertEquals(-2.0F, WorldMipBias.of(1280, 2560), "Performance");
        assertEquals(-83 / 32.0F, WorldMipBias.of(853, 2560), "Ultra Performance, -2.585");
    }

    /** Render sizes round differently at each window size; one bias per mode keeps one set of samplers. */
    @Test
    void everyWindowInAModeSharesItsBias() {
        float quality = WorldMipBias.of(1707, 2560);
        assertEquals(quality, WorldMipBias.of(1280, 1920));
        assertEquals(quality, WorldMipBias.of(911, 1366));
        assertEquals(quality, WorldMipBias.of(2560, 3840));
    }

    @Test
    void aMipmappedSamplerTakesTheBiasInPlaceOfItsOwn() {
        assertEquals(key(GL_NEAREST_MIPMAP_LINEAR, 0.0F, 4.0F, -2.0F), WorldMipBias.biasedKey(ATLAS, -2.0F));
        assertEquals(key(GL_NEAREST_MIPMAP_LINEAR, 0.0F, 4.0F, -2.0F),
                WorldMipBias.biasedKey(key(GL_NEAREST_MIPMAP_LINEAR, 0.0F, 4.0F, -1.0F), -2.0F), "set, not added");
        assertEquals(key(GL_LINEAR_MIPMAP_LINEAR, 0.0F, 4.0F, -1.0F),
                WorldMipBias.biasedKey(key(GL_LINEAR_MIPMAP_LINEAR, 0.0F, 4.0F, 0.0F), -1.0F));
    }

    @Test
    void aSamplerOfOneLevelIsKept() {
        assertNull(WorldMipBias.biasedKey(key(GL_NEAREST, 0.0F, 0.0F, 0.0F), -2.0F), "no mipmaps");
        assertNull(WorldMipBias.biasedKey(key(GL_LINEAR, 0.0F, 4.0F, 0.0F), -2.0F), "unmipped filter");
        assertNull(WorldMipBias.biasedKey(key(GL_NEAREST_MIPMAP_LINEAR, 0.0F, 0.0F, 0.0F), -2.0F), "base level only");
        assertNull(WorldMipBias.biasedKey(ATLAS, 0.0F), "no bias");
        assertNull(WorldMipBias.biasedKey(null, -2.0F), "unknown sampler");
    }

    /** Each sampler is looked up once per bias; a new bias makes its samplers afresh. */
    @Test
    void samplersAreMadeOncePerBias() {
        List<SamplerManager.SamplerKey> made = new ArrayList<>();
        WorldMipBias.set(-2.0F);
        assertEquals(100L, apply(7L, made));
        assertEquals(100L, apply(7L, made));
        assertEquals(List.of(key(GL_NEAREST_MIPMAP_LINEAR, 0.0F, 4.0F, -2.0F)), made);
        WorldMipBias.set(-1.0F);
        assertEquals(101L, apply(7L, made));
        assertEquals(key(GL_NEAREST_MIPMAP_LINEAR, 0.0F, 4.0F, -1.0F), made.get(1));
    }

    @Test
    void withoutABiasOrAKnownKeyTheSamplerIsKept() {
        List<SamplerManager.SamplerKey> made = new ArrayList<>();
        assertEquals(7L, apply(7L, made), "DLSS off");
        WorldMipBias.set(-2.0F);
        assertEquals(8L, WorldMipBias.apply(8L, sampler -> null, key -> 100L), "unknown key");
        assertEquals(List.of(), made);
    }

    @Test
    void theBiasFollowsTheJitter() {
        Upscale performance = new Upscale(Upscaling.DLSS, UpscaleQuality.PERFORMANCE, 1280, 720);
        assertEquals(-2.0F, PackFinalUpscale.mipBias(true, performance, 2560, 0.0F));
        assertEquals(-1.5F, PackFinalUpscale.mipBias(true, performance, 2560, 0.5F), "the player's offset");
        assertEquals(0.0F, PackFinalUpscale.mipBias(false, performance, 2560, 0.5F),
                "a frame DLSS doesn't upscale jittered");
        assertEquals(0.0F, PackFinalUpscale.mipBias(false, null, 0, 0.0F), "DLSS off");
    }

    @Test
    void theAtlasBindsBiased() {
        VulkanImage atlas = MaterialMapFixtures.markerImage();
        SamplerProfile biased = new SamplerProfile(0x20L, WorldMipBias.biasedKey(ATLAS, -2.0F));
        try {
            ChimeraTextureBindingState.bindTerrainAtlas(atlas, new SamplerProfile(0x10L, ATLAS), profile -> biased);
            assertEquals(0x20L, ChimeraTextureBindingState.capture(0, atlas).samplerOverride());
        } finally {
            ChimeraTextureBindingState.reset();
        }
    }

    /** A pack's own sampler is kept; once the pack is gone, VulkanMod may create a mipmapped one at its handle. */
    @Test
    void aNewSamplerAtARetiredHandleIsBiased() {
        WorldMipBias.set(-1.0F);
        assertEquals(7L, WorldMipBias.apply(7L, id -> null, key -> 50L));
        WorldMipBias.forget();
        assertEquals(50L, WorldMipBias.apply(7L, id -> ATLAS, key -> 50L));
    }

    /** Sampler 7 is the atlas; each made sampler gets the next id from 100. */
    private static long apply(long sampler, List<SamplerManager.SamplerKey> made) {
        return WorldMipBias.apply(sampler, id -> id == 7L ? ATLAS : null, key -> {
            made.add(key);
            return 99L + made.size();
        });
    }

    private static SamplerManager.SamplerKey key(int minFilter, float minLod, float maxLod, float lodBias) {
        return new SamplerManager.SamplerKey(minFilter, GL_NEAREST, GL_REPEAT, GL_REPEAT, GL_REPEAT, minLod, maxLod,
                lodBias, GL_NONE, GL_LEQUAL);
    }
}
