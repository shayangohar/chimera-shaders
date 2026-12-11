// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_FRAGMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT;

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
import net.chimera.render.ChimeraMainPass;
import net.chimera.render.ChimeraRenderer;
import net.chimera.render.PackStorageBufferDescriptor;
import net.chimera.render.shader.GlslCompiler;
import net.chimera.shaderpack.PackWorkers;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.shader.Pipeline;
import net.vulkanmod.vulkan.shader.SPIRVUtils;
import net.vulkanmod.vulkan.shader.descriptor.ImageDescriptor;
import net.vulkanmod.vulkan.shader.descriptor.UBO;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The pipelines that draw instances without a shader pack, built on first use and kept until the game's resources
 * reload or Flywheel's settings change. Render thread only.
 */
final class Programs {
    /** Sampler units in VulkanMod's numbering; the first three are the game's own for those textures. */
    static final int DIFFUSE_UNIT = 0;
    static final int OVERLAY_UNIT = 1;
    static final int LIGHT_UNIT = 2;
    static final int CRUMBLING_UNIT = 3;

    private static final int STAGES = VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT;
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    private static final Map<ProgramKey, Program> PROGRAMS = new HashMap<>();
    private static ShaderAssembly assembly;
    private static FlywheelSettings settings = FlywheelSettings.DEFAULT;

    private Programs() {
    }

    /** A pipeline and its buffer descriptors, in {@link Binding}'s order. */
    record Program(GraphicsPipeline pipeline, List<UBO> buffers) {
    }

    /**
     * Points a program's buffer descriptors, in {@link Binding}'s order, at a frame slot's buffers. VulkanMod binds
     * them as they are and writes to none; the draw values are bound from where the slot's buffer was last set.
     */
    static void attach(List<UBO> buffers, SlotData<GrownBuffer> slot) {
        buffers.get(Binding.UNIFORMS.ordinal()).setUniformBuffer(slot.uniforms.buffer());
        buffers.get(Binding.DRAW.ordinal()).setUniformBuffer(slot.draws.buffer());
        buffers.get(Binding.INSTANCES.ordinal()).setUniformBuffer(slot.instances.buffer());
        buffers.get(Binding.EMBEDDINGS.ordinal()).setUniformBuffer(slot.embeddings.buffer());
        buffers.get(Binding.LIGHT_LUT.ordinal()).setUniformBuffer(slot.lightTable.buffer());
        buffers.get(Binding.LIGHT_SECTIONS.ordinal()).setUniformBuffer(slot.lightData.buffer());
    }

    /** The shaders as the game's resources now hold them, under Flywheel's settings as last followed. */
    static ShaderAssembly assembly() {
        if (assembly == null) assembly = new ShaderAssembly(new ShaderSources(Programs::read), settings);
        return assembly;
    }

    /** Keeps the pipelines in step with Flywheel's settings: a change drops them, to be built again. */
    static void follow(FlywheelSettings current) {
        if (current.equals(settings)) return;
        clear();
        settings = current;
    }

    /** @throws IllegalStateException when a shader is missing or does not compile */
    static Program get(ProgramKey key) {
        return PROGRAMS.computeIfAbsent(key, Programs::build);
    }

    /** Drops every pipeline, a pack's instanced builds too; the next draws build theirs afresh. */
    static void clear() {
        PROGRAMS.values().forEach(program -> program.pipeline.scheduleCleanUp());
        PROGRAMS.clear();
        assembly = null;
        ChimeraMainPass pass = ChimeraRenderer.getMainPass();
        if (pass != null) pass.forgetLaneVariants();
    }

    private static Program build(ProgramKey key) {
        long start = System.nanoTime();
        String name = "chimera_flywheel/" + key.instance().vertexShader().getPath() + "/"
                + key.materialFragment().getPath() + "/" + key.context();
        List<UBO> buffers = List.of(new UBO(Binding.UNIFORMS.ordinal(), STAGES, FlwUniform.BYTES, null),
                new UBO(Binding.DRAW.ordinal(), STAGES, InstancedDraw.UNIFORM_BYTES, null),
                storage(Binding.INSTANCES), storage(Binding.EMBEDDINGS), storage(Binding.LIGHT_LUT),
                storage(Binding.LIGHT_SECTIONS));
        List<ImageDescriptor> images = new ArrayList<>(List.of(
                sampler(Binding.DIFFUSE_TEXTURE, "flw_diffuseTex", DIFFUSE_UNIT),
                sampler(Binding.OVERLAY_TEXTURE, "flw_overlayTex", OVERLAY_UNIT),
                sampler(Binding.LIGHT_TEXTURE, "flw_lightTex", LIGHT_UNIT)));
        if (key.context() == ProgramKey.Context.CRUMBLING) {
            images.add(sampler(Binding.CRUMBLING_TEXTURE, "_flw_crumblingTex", CRUMBLING_UNIT));
        }
        Pipeline.Builder builder = new Pipeline.Builder(MeshPool.FORMAT, name);
        builder.setUniforms(buffers, images);
        // the two stages compile side by side, each a good part of a frame
        List<SPIRVUtils.SPIRV> stages = PackWorkers.map(List.of(
                new Stage(name + ".vert", assembly().vertex(key), Shaderc.shaderc_glsl_vertex_shader),
                new Stage(name + ".frag", assembly().fragment(key), Shaderc.shaderc_glsl_fragment_shader)),
                Programs::compile);
        try {
            builder.setSPIRVs(stages.get(0), stages.get(1));
            Program program = new Program(builder.createGraphicsPipeline(), buffers);
            LOGGER.debug("[chimera] flywheel: built {} in {} ms", name, (System.nanoTime() - start) / 1_000_000);
            return program;
        } finally {
            // the pipeline keeps its modules, not the code they were made from
            stages.forEach(SPIRVUtils.SPIRV::free);
        }
    }

    private record Stage(String name, String glsl, int kind) {
    }

    /** A storage buffer bound whole from whatever buffer is attached at the draw. */
    private static UBO storage(Binding binding) {
        return new PackStorageBufferDescriptor(binding.ordinal(), STAGES, 0, -1);
    }

    private static ImageDescriptor sampler(Binding binding, String name, int unit) {
        return new ImageDescriptor(binding.ordinal(), "sampler2D", name, unit);
    }

    private static SPIRVUtils.SPIRV compile(Stage stage) {
        ByteBuffer code = GlslCompiler.compile(stage.name, stage.glsl, stage.kind, GlslCompiler::optimize);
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
