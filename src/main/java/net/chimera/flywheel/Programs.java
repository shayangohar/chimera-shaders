// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_FRAGMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.chimera.flywheel.ShaderAssembly.Binding;
import net.chimera.render.PackStorageBufferDescriptor;
import net.chimera.render.shader.GlslCompiler;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.shader.Pipeline;
import net.vulkanmod.vulkan.shader.SPIRVUtils;
import net.vulkanmod.vulkan.shader.descriptor.ImageDescriptor;
import net.vulkanmod.vulkan.shader.descriptor.UBO;
import net.vulkanmod.vulkan.shader.layout.AlignedStruct;
import net.vulkanmod.vulkan.util.MappedBuffer;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;

/**
 * The pipelines that draw instances when no shader pack is loaded, built on first use and kept across level
 * reloads until the game's resources are. Render thread only.
 */
final class Programs {
    /** The texture units the samplers read, in VulkanMod's numbering: the game's own for these three textures. */
    static final int DIFFUSE_UNIT = 0;
    static final int OVERLAY_UNIT = 1;
    static final int LIGHT_UNIT = 2;
    static final int CRUMBLING_UNIT = 3;
    /** The value of {@code _chimera_draw} for the draw being recorded; VulkanMod copies it out with each bind. */
    static final MappedBuffer DRAW = new MappedBuffer(16);

    private static final int STAGES = VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT;
    private static final Map<ProgramKey, Program> PROGRAMS = new HashMap<>();
    private static ShaderAssembly assembly;

    private Programs() {
    }

    /** A pipeline and the buffer descriptors a draw points at its frame slot's buffers. */
    record Program(GraphicsPipeline pipeline, UBO uniforms, UBO instances, UBO embeddings, UBO lightLut,
                   UBO lightSections) {
        /** VulkanMod binds these whole; the uniform block alone is written by nobody but its slot. */
        void attach(SlotData<GrownBuffer> slot, GrownBuffer noLight) {
            uniforms.setUniformBuffer(slot.uniforms.buffer());
            instances.setUniformBuffer(slot.instances.buffer());
            embeddings.setUniformBuffer(slot.embeddings.buffer());
            lightLut.setUniformBuffer(noLight.buffer());
            lightSections.setUniformBuffer(noLight.buffer());
        }
    }

    /** @throws IllegalStateException when a shader is missing or does not compile */
    static Program get(ProgramKey key) {
        return PROGRAMS.computeIfAbsent(key, Programs::build);
    }

    /** Drops every pipeline; the next draw builds its own again from the shaders then loaded. */
    static void clear() {
        PROGRAMS.values().forEach(program -> program.pipeline.scheduleCleanUp());
        PROGRAMS.clear();
        assembly = null;
    }

    private static Program build(ProgramKey key) {
        if (assembly == null) assembly = new ShaderAssembly(new ShaderSources(Programs::read));
        String name = "chimera_flywheel/" + key.instance().vertexShader().getPath() + "/"
                + key.materialFragment().getPath() + "/" + key.context();
        UBO uniforms = new UBO(Binding.UNIFORMS.ordinal(), STAGES, FlwUniform.BYTES, null);
        AlignedStruct.Builder draw = new AlignedStruct.Builder();
        // an ivec4, which VulkanMod lays out and copies as it does a vec4
        draw.addUniformInfo("vec4", "_chimera_draw");
        UBO drawValues = draw.buildUBO(Binding.DRAW.ordinal(), STAGES);
        drawValues.getUniforms().get(0).setSupplier(() -> DRAW);
        UBO instances = storage(Binding.INSTANCES);
        UBO embeddings = storage(Binding.EMBEDDINGS);
        UBO lightLut = storage(Binding.LIGHT_LUT);
        UBO lightSections = storage(Binding.LIGHT_SECTIONS);
        List<ImageDescriptor> images = new ArrayList<>(List.of(
                sampler(Binding.DIFFUSE_TEXTURE, "flw_diffuseTex", DIFFUSE_UNIT),
                sampler(Binding.OVERLAY_TEXTURE, "flw_overlayTex", OVERLAY_UNIT),
                sampler(Binding.LIGHT_TEXTURE, "flw_lightTex", LIGHT_UNIT)));
        if (key.context() == ProgramKey.Context.CRUMBLING) {
            images.add(sampler(Binding.CRUMBLING_TEXTURE, "_flw_crumblingTex", CRUMBLING_UNIT));
        }
        Pipeline.Builder builder = new Pipeline.Builder(DefaultVertexFormat.NEW_ENTITY, name);
        builder.setUniforms(List.of(uniforms, drawValues, instances, embeddings, lightLut, lightSections), images);
        SPIRVUtils.SPIRV vertex = compile(name + ".vert", assembly.vertex(key), Shaderc.shaderc_glsl_vertex_shader);
        SPIRVUtils.SPIRV fragment = null;
        try {
            fragment = compile(name + ".frag", assembly.fragment(key), Shaderc.shaderc_glsl_fragment_shader);
            builder.setSPIRVs(vertex, fragment);
            return new Program(builder.createGraphicsPipeline(), uniforms, instances, embeddings, lightLut,
                    lightSections);
        } finally {
            // the pipeline keeps its modules, not the code they were made from
            vertex.free();
            if (fragment != null) fragment.free();
        }
    }

    /** A storage buffer bound whole from whatever buffer is attached at the draw. */
    private static UBO storage(Binding binding) {
        return new PackStorageBufferDescriptor(binding.ordinal(), STAGES, 0, -1);
    }

    private static ImageDescriptor sampler(Binding binding, String name, int unit) {
        return new ImageDescriptor(binding.ordinal(), "sampler2D", name, unit);
    }

    private static SPIRVUtils.SPIRV compile(String name, String glsl, int kind) {
        ByteBuffer code = GlslCompiler.compile(name, glsl, kind, GlslCompiler::optimize);
        return SPIRVUtils.SPIRV.ownedBuffer(code, () -> MemoryUtil.memFree(code));
    }

    /** {@code namespace:path} is the resource {@code namespace:flywheel/path}, as Flywheel lays its shaders out. */
    private static String read(ResourceLocation shader) throws IOException {
        Optional<Resource> resource = Minecraft.getInstance().getResourceManager().getResource(
                ResourceLocation.fromNamespaceAndPath(shader.getNamespace(), "flywheel/" + shader.getPath()));
        if (resource.isEmpty()) return null;
        try (InputStream in = resource.get().open()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
