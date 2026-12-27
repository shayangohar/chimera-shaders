// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import com.mojang.blaze3d.vertex.VertexFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import net.chimera.render.PackStorageBufferOwner;
import net.vulkanmod.render.vertex.CustomVertexFormat;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.shader.descriptor.UBO;

import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT;

/**
 * Builds a pack's dh_* programs around Distant Horizons' records, which their draws bind as storage buffers. So does
 * dh_generic for now, whose boxes Distant Horizons keeps in instances of another layout.
 */
public final class LodPipelines {
    /** The records in place of a vertex layout. Their motion for DLSS is not the program's to write. */
    private static final PackPipelines.VertexVariant RECORDS = new PackPipelines.VertexVariant() {
        @Override
        public VertexFormat format() {
            return CustomVertexFormat.NONE;
        }

        @Override
        public ObjectMotionOutput.Stages stages(String boundVertex, String boundFragment, int firstBinding) {
            return new ObjectMotionOutput.Stages(LodStages.drawn(boundVertex, firstBinding), boundFragment);
        }

        @Override
        public PackDescriptorLayout descriptors(PackDescriptorLayout program, int firstBinding) {
            List<PackDescriptorLayout.StorageBuffer> storage = new ArrayList<>(program.storageBuffers());
            for (int i = 0; i < LodStages.BUFFERS; i++) {
                // no pack buffer has a negative index
                storage.add(new PackDescriptorLayout.StorageBuffer(firstBinding + i, VK_SHADER_STAGE_VERTEX_BIT, 0,
                        -1 - i));
            }
            return new PackDescriptorLayout(program.uniformBlocks(), storage, program.images(),
                    program.pushConstants());
        }

        @Override
        public boolean writesMotion() {
            return false;
        }
    };

    private LodPipelines() {}

    /**
     * A pack's dh_* program, its stages compiled here, on any thread; the render thread creates the pipeline.
     *
     * @throws RuntimeException when the program does not build
     */
    public static Supplier<? extends PackPipelines.RoutedPipeline> compile(PackProgramPlan plan,
            PackAdvancedResourcePlan advancedResources, PackStorageBufferOwner storageOwner) {
        return plan.familyAdapter().stage().shadowPass()
                ? PackPipelines.compileShadowVariant(plan, RECORDS, advancedResources, storageOwner)
                : PackPipelines.compileTerrainVariant(plan, RECORDS, advancedResources, storageOwner);
    }

    /** The descriptors of {@code pipeline}'s quad records, block models and section origins, in that order. */
    public static List<UBO> buffers(GraphicsPipeline pipeline) {
        // they have the highest bindings of its buffers
        List<UBO> all = pipeline.getBuffers();
        return all.subList(all.size() - LodStages.BUFFERS, all.size());
    }
}
