// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import net.vulkanmod.vulkan.texture.SamplerManager;

import java.util.function.LongFunction;
import java.util.function.ToLongFunction;

import static org.lwjgl.opengl.GL11.GL_LINEAR_MIPMAP_LINEAR;
import static org.lwjgl.opengl.GL11.GL_LINEAR_MIPMAP_NEAREST;
import static org.lwjgl.opengl.GL11.GL_NEAREST_MIPMAP_LINEAR;
import static org.lwjgl.opengl.GL11.GL_NEAREST_MIPMAP_NEAREST;

/**
 * NVIDIA's texture LOD bias while DLSS upscales the jittered world: log2(render width / output width) - 1, so world
 * textures keep the detail of the output size. The mipmapped samplers of world programs take it; post, shadow and
 * the GUI don't. Render thread only.
 */
final class WorldMipBias {
    /** Steps the bias is rounded to, so every window size in a mode shares its samplers. */
    private static final float STEPS_PER_LEVEL = 32.0F;

    private static float bias;
    /** The biased sampler for each sampler seen at this bias. */
    private static final Long2LongOpenHashMap biased = new Long2LongOpenHashMap();

    private WorldMipBias() {}

    /** The bias for a {@code renderWidth} image upscaled to {@code outputWidth}. */
    static float of(int renderWidth, int outputWidth) {
        double levels = Math.log((double) renderWidth / outputWidth) / Math.log(2.0) - 1.0;
        return Math.round(levels * STEPS_PER_LEVEL) / STEPS_PER_LEVEL;
    }

    /** Sets this frame's bias; zero while DLSS doesn't upscale a jittered world. */
    static void set(float value) {
        if (value == bias) return;
        bias = value;
        forget();
    }

    /** Forgets every sampler, since a retired pack's textures destroy theirs and a new one may take its handle. */
    static void forget() {
        biased.clear();
    }

    static float bias() {
        return bias;
    }

    /** {@code sampler} at this frame's bias when it is a known mipmapped sampler, else as is. */
    static long apply(long sampler) {
        return apply(sampler, id -> KnownSamplers.host().profile(id).key(), SamplerManager::getTextureSampler);
    }

    /** {@link #apply(long)} with the key lookup and sampler cache given. */
    static long apply(long sampler, LongFunction<SamplerManager.SamplerKey> keys,
            ToLongFunction<SamplerManager.SamplerKey> samplers) {
        if (bias == 0.0F || sampler == 0L) return sampler;
        long known = biased.get(sampler);
        if (known != 0L) return known;
        SamplerManager.SamplerKey key = biasedKey(keys.apply(sampler), bias);
        long result = key == null ? sampler : samplers.applyAsLong(key);
        biased.put(sampler, result);
        return result;
    }

    /** {@code profile} at this frame's bias, as {@link #apply(long)}. */
    static SamplerProfile apply(SamplerProfile profile) {
        if (bias == 0.0F) return profile;
        SamplerManager.SamplerKey key = biasedKey(profile.key() != null ? profile.key()
                : KnownSamplers.host().profile(profile.id()).key(), bias);
        return key == null ? profile : new SamplerProfile(SamplerManager.getTextureSampler(key), key);
    }

    /**
     * {@code key} with its LOD bias set to {@code bias}, replacing any earlier one; null when the key is unknown,
     * reads one level or the bias is zero. OpenGL samplers carry no bias of their own under Iris.
     */
    static SamplerManager.SamplerKey biasedKey(SamplerManager.SamplerKey key, float bias) {
        if (key == null || bias == 0.0F || key.maxLod() <= key.minLod() || !mipmapped(key.minFilter())) return null;
        return new SamplerManager.SamplerKey(key.minFilter(), key.magFilter(), key.wrapS(), key.wrapT(), key.wrapR(),
                key.minLod(), key.maxLod(), bias, key.compareMode(), key.compareFunc());
    }

    private static boolean mipmapped(int minFilter) {
        return minFilter == GL_NEAREST_MIPMAP_NEAREST || minFilter == GL_LINEAR_MIPMAP_NEAREST
                || minFilter == GL_NEAREST_MIPMAP_LINEAR || minFilter == GL_LINEAR_MIPMAP_LINEAR;
    }
}
