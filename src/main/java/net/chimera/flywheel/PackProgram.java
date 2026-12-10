// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.chimera.flywheel.ShaderAssembly.Binding;
import net.chimera.render.LaneVariants;
import net.chimera.shaderpack.PackDescriptorLayout;
import net.chimera.shaderpack.PackPipelines;
import net.vulkanmod.vulkan.shader.descriptor.UBO;

/**
 * A shader pack's block-entity program built for one kind of instance: the pack's program with Flywheel's vertex
 * stage in front of its own.
 *
 * @param buffers the descriptors of the instanced stage's buffers, in {@link Binding}'s order
 */
record PackProgram(PackPipelines.PackEntity entity, List<UBO> buffers) {
    /** The buffers the instanced stage adds after the pack program's own descriptors, {@link Binding}'s first. */
    private static final int BUFFERS = Binding.LIGHT_SECTIONS.ordinal() + 1;

    /** @throws IllegalStateException when the program does not build around the instanced stage */
    static PackProgram build(LaneVariants.Builder lane, ProgramKey key) {
        PackPipelines.PackEntity entity = lane.build(new Stage(key));
        if (entity == null) {
            throw new IllegalStateException("the pack's program did not build for " + key.instance().vertexShader());
        }
        // the stage's buffers have the highest bindings of all
        List<UBO> all = entity.pipeline().getBuffers().stream().sorted(Comparator.comparingInt(UBO::getBinding))
                .toList();
        return new PackProgram(entity, all.subList(all.size() - BUFFERS, all.size()));
    }

    private record Stage(ProgramKey key) implements PackPipelines.VertexVariant {
        @Override
        public VertexFormat format() {
            // what Flywheel's meshes are written as
            return DefaultVertexFormat.NEW_ENTITY;
        }

        @Override
        public String vertex(String boundVertex, int firstBinding) {
            return Programs.assembly().packVertex(key, boundVertex, firstBinding);
        }

        @Override
        public PackDescriptorLayout descriptors(PackDescriptorLayout program, int firstBinding) {
            List<PackDescriptorLayout.UniformBlock> blocks = new ArrayList<>(program.uniformBlocks());
            blocks.add(block(firstBinding, Binding.UNIFORMS, FlwUniform.BYTES));
            blocks.add(block(firstBinding, Binding.DRAW, InstancedDraw.UNIFORM_BYTES));
            List<PackDescriptorLayout.StorageBuffer> storage = new ArrayList<>(program.storageBuffers());
            for (int i = Binding.INSTANCES.ordinal(); i < BUFFERS; i++) {
                // bound whole from the buffer attached at the draw; no pack buffer has a negative index
                storage.add(new PackDescriptorLayout.StorageBuffer(firstBinding + i, VK_SHADER_STAGE_VERTEX_BIT, 0,
                        -1 - i));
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
