// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT;

import com.mojang.blaze3d.vertex.VertexFormat;
import dev.engine_room.flywheel.api.instance.InstanceType;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.chimera.flywheel.ShaderAssembly.Binding;
import net.chimera.render.LaneVariants;
import net.chimera.render.shader.ChimeraTerrainPipelines;
import net.chimera.shaderpack.PackDescriptorLayout;
import net.chimera.shaderpack.PackPipelines;
import net.minecraft.resources.ResourceLocation;
import net.vulkanmod.vulkan.device.DeviceManager;
import net.vulkanmod.vulkan.shader.descriptor.UBO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A shader pack's program built for one kind of instance: the pack's program with Flywheel's vertex stage in front
 * of its own, a block-entity program's or, for block geometry, a terrain or water program's.
 *
 * @param buffers the descriptors of the instanced stage's buffers, in {@link Binding}'s order
 */
record PackProgram(PackPipelines.RoutedPipeline built, List<UBO> buffers) {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    /** How many buffers the instanced stage adds after the pack program's descriptors: {@link Binding}'s first six. */
    private static final int BUFFERS = Binding.LIGHT_SECTIONS.ordinal() + 1;

    /**
     * What tells one build of a lane's program from another: the pack's own fragment stage does the rest. Builds go
     * when Flywheel's shaders or settings change ({@link Programs#clear}).
     */
    record Kind(InstanceType<?> instance, ResourceLocation materialVertex, ResourceLocation light,
                ProgramKey.Context context) {
        static Kind of(ProgramKey key) {
            return new Kind(key.instance(), key.materialVertex(), key.light(), key.context());
        }
    }

    /**
     * @param terrain whether the lane's program is a terrain or water program
     * @throws IllegalStateException when the program does not build around the instanced stage
     */
    static PackProgram build(LaneVariants.Builder lane, ProgramKey key, boolean terrain) {
        long start = System.nanoTime();
        PackPipelines.RoutedPipeline built = lane.build(new Stage(key, terrain));
        LOGGER.debug("[chimera] flywheel: built the pack's program for {} {} in {} ms", key.instance().vertexShader(),
                key.context(), (System.nanoTime() - start) / 1_000_000);
        // the stage's buffers have the highest bindings of all
        List<UBO> all = built.pipeline().getBuffers().stream().sorted(Comparator.comparingInt(UBO::getBinding))
                .toList();
        return new PackProgram(built, all.subList(all.size() - BUFFERS, all.size()));
    }

    private record Stage(ProgramKey key, boolean terrain) implements PackPipelines.VertexVariant {
        @Override
        public VertexFormat format() {
            return MeshPool.FORMAT;
        }

        @Override
        public String vertex(String boundVertex, int firstBinding) {
            if (!terrain) return Programs.assembly().packVertex(key, boundVertex, firstBinding);
            String vertex = Programs.assembly().packTerrainVertex(key, boundVertex, firstBinding);
            return ChimeraTerrainPipelines.separateAoActive() ? ChimeraTerrainPipelines.withSeparateAo(vertex) : vertex;
        }

        @Override
        public PackDescriptorLayout descriptors(PackDescriptorLayout program, int firstBinding) {
            List<PackDescriptorLayout.UniformBlock> blocks = new ArrayList<>(program.uniformBlocks());
            blocks.add(block(firstBinding, Binding.UNIFORMS,
                    PackPipelines.drawsInstanceMotion() ? FlwUniform.MOTION_BYTES : FlwUniform.BYTES));
            blocks.add(block(firstBinding, Binding.DRAW, InstancedDraw.UNIFORM_BYTES));
            List<PackDescriptorLayout.StorageBuffer> storage = new ArrayList<>(program.storageBuffers());
            for (int i = Binding.INSTANCES.ordinal(); i < BUFFERS; i++) {
                // bound whole from the buffer attached at the draw; no pack buffer has a negative index
                storage.add(new PackDescriptorLayout.StorageBuffer(firstBinding + i, VK_SHADER_STAGE_VERTEX_BIT, 0,
                        -1 - i));
            }
            int limit = DeviceManager.deviceProperties.limits().maxDescriptorSetStorageBuffersDynamic();
            if (storage.size() > limit) {
                throw new IllegalStateException("the device binds " + limit + " storage buffers a draw; the pack's "
                        + "program and the instances need " + storage.size());
            }
            return new PackDescriptorLayout(blocks, storage, program.images(), program.pushConstants());
        }

        /** A block of {@code bytes} with no fields: its buffer is attached at the draw. */
        private static PackDescriptorLayout.UniformBlock block(int firstBinding, Binding binding, int bytes) {
            return new PackDescriptorLayout.UniformBlock(firstBinding + binding.ordinal(),
                    VK_SHADER_STAGE_VERTEX_BIT, bytes, List.of());
        }
    }
}
