// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import java.util.HashSet;
import java.util.Set;
import net.minecraft.resources.ResourceLocation;

/**
 * Composes a program's two stages as Vulkan GLSL. The instance, material, fog, cutout and light shaders are the
 * mods' own, written for Flywheel's OpenGL backends; around them go Chimera's versions of the internals those
 * backends supply, which read storage buffers and one uniform block instead of buffer textures and loose uniforms.
 */
final class ShaderAssembly {
    /** A descriptor binding the internals declare; a pipeline's layout has them in this order. */
    enum Binding {
        UNIFORMS, DRAW, INSTANCES, EMBEDDINGS, LIGHT_LUT, LIGHT_SECTIONS, DIFFUSE_TEXTURE, OVERLAY_TEXTURE,
        LIGHT_TEXTURE,
        /** Declared by breaking-overlay programs only. */
        CRUMBLING_TEXTURE
    }

    private static final ResourceLocation API_VERTEX = internal("api.vert");
    private static final ResourceLocation API_FRAGMENT = internal("api.frag");
    private static final ResourceLocation MAIN_VERTEX = internal("main.vert");
    private static final ResourceLocation MAIN_FRAGMENT = internal("main.frag");
    /** Flywheel's cutout that discards nothing; with it a program has no discard at all. */
    private static final ResourceLocation NO_CUTOUT = ResourceLocation.fromNamespaceAndPath("flywheel",
            "cutout/off.glsl");

    private final ShaderSources sources;

    ShaderAssembly(ShaderSources sources) {
        this.sources = sources;
    }

    private static ResourceLocation internal(String file) {
        return ResourceLocation.fromNamespaceAndPath("chimera", "internal/" + file);
    }

    /** @throws IllegalStateException when a shader file is missing or includes itself */
    String vertex(ProgramKey key) {
        StringBuilder glsl = header(key);
        Set<ResourceLocation> done = new HashSet<>();
        sources.append(API_VERTEX, done, glsl);
        glsl.append(InstanceGlsl.struct(key.instance().layout())).append('\n');
        sources.append(key.instance().vertexShader(), done, glsl);
        sources.append(key.materialVertex(), done, glsl);
        glsl.append(InstanceGlsl.unpack(key.instance().layout())).append('\n');
        sources.append(MAIN_VERTEX, done, glsl);
        return glsl.toString();
    }

    /** @throws IllegalStateException when a shader file is missing or includes itself */
    String fragment(ProgramKey key) {
        StringBuilder glsl = header(key);
        if (!key.cutout().equals(NO_CUTOUT)) glsl.append("#define _FLW_USE_DISCARD\n");
        Set<ResourceLocation> done = new HashSet<>();
        sources.append(API_FRAGMENT, done, glsl);
        sources.append(key.materialFragment(), done, glsl);
        sources.append(key.fog(), done, glsl);
        sources.append(key.light(), done, glsl);
        sources.append(key.cutout(), done, glsl);
        sources.append(MAIN_FRAGMENT, done, glsl);
        return glsl.toString();
    }

    private static StringBuilder header(ProgramKey key) {
        StringBuilder glsl = new StringBuilder("#version 460\n");
        if (key.context() == ProgramKey.Context.EMBEDDED) glsl.append("#define FLW_EMBEDDED\n");
        if (key.context() == ProgramKey.Context.CRUMBLING) glsl.append("#define _FLW_CRUMBLING\n");
        // light on moving structures is smoothed the way chunk meshing smooths it, Flywheel's default
        glsl.append("#define _FLW_LIGHT_SMOOTHNESS 2\n");
        for (Binding binding : Binding.values()) {
            glsl.append("#define _CHIMERA_").append(binding).append(' ').append(binding.ordinal()).append('\n');
        }
        return glsl.append('\n').append(FlwUniform.glsl(Binding.UNIFORMS.ordinal())).append('\n');
    }
}
