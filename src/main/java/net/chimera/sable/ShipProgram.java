// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable;

import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT;

import com.mojang.blaze3d.vertex.VertexFormat;
import java.util.ArrayList;
import java.util.List;
import net.chimera.render.LaneVariants;
import net.chimera.render.shader.ChimeraTerrainPipelines;
import net.chimera.shaderpack.ObjectMotionOutput;
import net.chimera.shaderpack.PackDescriptorLayout;
import net.chimera.shaderpack.PackPipelines;
import net.chimera.shaderpack.ShipTerrainStage;
import net.vulkanmod.vulkan.device.DeviceManager;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.shader.descriptor.UBO;

/**
 * A pack's terrain, water or shadow program built to draw ships.
 *
 * @param sections the descriptor of the drawn sections' records
 */
record ShipProgram(PackPipelines.RoutedPipeline built, UBO sections) {
    /** The program, or null while it compiles; throws when it does not build. */
    static ShipProgram get(LaneVariants variants) {
        Stage stage = new Stage(ChimeraTerrainPipelines.getTerrainVertexFormat());
        return variants.get(stage, stage, built -> {
            List<UBO> buffers = built.pipeline().getBuffers();
            return new ShipProgram(built, buffers.get(buffers.size() - 1));
        });
    }

    GraphicsPipeline pipeline() {
        return built.pipeline();
    }

    /** @param format the terrain vertex the ships' meshes are built in */
    private record Stage(VertexFormat format) implements PackPipelines.VertexVariant {
        @Override
        public ObjectMotionOutput.Stages stages(String boundVertex, String boundFragment, int firstBinding) {
            return new ObjectMotionOutput.Stages(ShipTerrainStage.of(boundVertex, firstBinding), boundFragment);
        }

        @Override
        public ObjectMotionOutput.Stages withMotion(ObjectMotionOutput.Stages plain,
                                                    List<PackDescriptorLayout.Field> hostFields, int location) {
            return ShipTerrainStage.withMotion(plain.vertex(), plain.fragment(), hostFields, location);
        }

        @Override
        public PackDescriptorLayout descriptors(PackDescriptorLayout program, int firstBinding) {
            List<PackDescriptorLayout.StorageBuffer> storage = new ArrayList<>(program.storageBuffers());
            // no pack buffer has a negative index
            storage.add(new PackDescriptorLayout.StorageBuffer(firstBinding, VK_SHADER_STAGE_VERTEX_BIT, 0, -1));
            int limit = DeviceManager.deviceProperties.limits().maxDescriptorSetStorageBuffersDynamic();
            if (storage.size() > limit) {
                throw new IllegalStateException("the device binds " + limit + " storage buffers a draw; the pack's "
                        + "program and a ship need " + storage.size());
            }
            return new PackDescriptorLayout(program.uniformBlocks(), storage, program.images(),
                    program.pushConstants());
        }

        /** As the log names it. */
        @Override
        public String toString() {
            return "ships";
        }
    }
}
