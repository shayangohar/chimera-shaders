// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_FRAGMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.chimera.flywheel.ShaderAssembly.Binding;
import net.chimera.render.ChimeraMainPass;
import net.chimera.render.ChimeraRenderer;
import net.chimera.render.shader.HostPipelineLayout;
import net.chimera.shaderpack.PackDescriptorLayout;
import net.chimera.shaderpack.SelectorNamespace;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.shader.descriptor.UBO;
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
    /** The instanced stage's buffers: {@link Binding}'s first six. */
    private static final int BUFFERS = Binding.LIGHT_SECTIONS.ordinal() + 1;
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

    /** @throws RuntimeException when a shader is missing or does not compile */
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
        List<PackDescriptorLayout.ImageSlot> images = new ArrayList<>(List.of(
                sampler(Binding.DIFFUSE_TEXTURE, "flw_diffuseTex", DIFFUSE_UNIT),
                sampler(Binding.OVERLAY_TEXTURE, "flw_overlayTex", OVERLAY_UNIT),
                sampler(Binding.LIGHT_TEXTURE, "flw_lightTex", LIGHT_UNIT)));
        if (key.context() == ProgramKey.Context.CRUMBLING) {
            images.add(sampler(Binding.CRUMBLING_TEXTURE, "_flw_crumblingTex", CRUMBLING_UNIT));
        }
        PackDescriptorLayout layout = withInstanceBuffers(new PackDescriptorLayout(List.of(), images, null), 0,
                STAGES, FlwUniform.BYTES);
        // the stages compile side by side, through the SPIR-V cache
        GraphicsPipeline pipeline = HostPipelineLayout.create(name, MeshPool.FORMAT, layout, assembly().vertex(key),
                assembly().fragment(key), HostPipelineLayout.UniformSource.HOST_ONLY, false);
        LOGGER.debug("[chimera] flywheel: built {} in {} ms", name, (System.nanoTime() - start) / 1_000_000);
        return new Program(pipeline, buffers(pipeline));
    }

    /**
     * {@code program}'s layout with the instanced stage's buffers after it from binding {@code first}, in
     * {@link Binding}'s order; each is bound whole from the buffer attached at the draw.
     */
    static PackDescriptorLayout withInstanceBuffers(PackDescriptorLayout program, int first, int stages,
                                                    int uniformBytes) {
        List<PackDescriptorLayout.UniformBlock> blocks = new ArrayList<>(program.uniformBlocks());
        blocks.add(new PackDescriptorLayout.UniformBlock(first + Binding.UNIFORMS.ordinal(), stages, uniformBytes,
                List.of()));
        blocks.add(new PackDescriptorLayout.UniformBlock(first + Binding.DRAW.ordinal(), stages,
                InstancedDraw.UNIFORM_BYTES, List.of()));
        List<PackDescriptorLayout.StorageBuffer> storage = new ArrayList<>(program.storageBuffers());
        for (int i = Binding.INSTANCES.ordinal(); i < BUFFERS; i++) {
            // no pack buffer has a negative index
            storage.add(new PackDescriptorLayout.StorageBuffer(first + i, stages, 0, -1 - i));
        }
        return new PackDescriptorLayout(blocks, storage, program.images(), program.pushConstants());
    }

    /** {@code instanced} with the images of a depth layer's fragment stage ({@link ShaderAssembly#packLayer}). */
    static PackDescriptorLayout withLayerSamplers(PackDescriptorLayout instanced, int first) {
        List<Integer> units = new ArrayList<>(List.of(DIFFUSE_UNIT));
        units.addAll(SelectorNamespace.LAYER_BOUND_SLOTS);
        List<PackDescriptorLayout.ImageSlot> images = new ArrayList<>(instanced.images());
        for (int i = 0; i < units.size(); i++) {
            images.add(new PackDescriptorLayout.ImageSlot(first + BUFFERS + i, "sampler2D",
                    ShaderAssembly.LAYER_SAMPLERS.get(i), units.get(i)));
        }
        return instanced.withImages(images);
    }

    /** The instanced stage's buffer descriptors in {@code pipeline}, the highest bindings of its buffers. */
    static List<UBO> buffers(GraphicsPipeline pipeline) {
        List<UBO> all = pipeline.getBuffers().stream().sorted(Comparator.comparingInt(UBO::getBinding)).toList();
        return all.subList(all.size() - BUFFERS, all.size());
    }

    private static PackDescriptorLayout.ImageSlot sampler(Binding binding, String name, int unit) {
        return new PackDescriptorLayout.ImageSlot(binding.ordinal(), "sampler2D", name, unit);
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
