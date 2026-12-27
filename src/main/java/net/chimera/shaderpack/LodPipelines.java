// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import com.mojang.blaze3d.vertex.VertexFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import net.chimera.render.PackStorageBufferOwner;
import net.vulkanmod.render.vertex.CustomVertexFormat;
import net.vulkanmod.vulkan.device.DeviceManager;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.shader.descriptor.UBO;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;

import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT;

/** Builds a pack's dh_* programs around Distant Horizons' records, which their draws bind as storage buffers. */
public final class LodPipelines {
    /**
     * The records in place of a vertex layout: dh_generic's boxes, or quads. Their motion for DLSS is not the program's
     * to write.
     */
    private record Records(boolean boxes) implements PackPipelines.VertexVariant {
        @Override
        public VertexFormat format() {
            return CustomVertexFormat.NONE;
        }

        @Override
        public ObjectMotionOutput.Stages stages(String boundVertex, String boundFragment, int firstBinding) {
            return new ObjectMotionOutput.Stages(boxes ? LodStages.drawnAsBoxes(boundVertex, firstBinding)
                    : LodStages.drawn(boundVertex, firstBinding), boundFragment);
        }

        @Override
        public PackDescriptorLayout descriptors(PackDescriptorLayout program, int firstBinding) {
            return LodPipelines.descriptors(program, firstBinding);
        }

        @Override
        public boolean writesMotion() {
            return false;
        }
    }

    private LodPipelines() {}

    /** {@code program}'s descriptors and the records'. */
    static PackDescriptorLayout descriptors(PackDescriptorLayout program, int firstBinding) {
        List<PackDescriptorLayout.StorageBuffer> storage = new ArrayList<>(program.storageBuffers());
        for (int i = 0; i < LodStages.BUFFERS; i++) {
            // no pack buffer has a negative index
            storage.add(new PackDescriptorLayout.StorageBuffer(firstBinding + i, VK_SHADER_STAGE_VERTEX_BIT, 0,
                    -1 - i));
        }
        VkPhysicalDeviceProperties device = DeviceManager.deviceProperties;
        if (device != null && storage.size() > device.limits().maxDescriptorSetStorageBuffersDynamic()) {
            throw new IllegalStateException("the pack's program and LODs need " + storage.size() + " storage buffers a "
                    + "draw; the device binds " + device.limits().maxDescriptorSetStorageBuffersDynamic());
        }
        return new PackDescriptorLayout(program.uniformBlocks(), storage, program.images(), program.pushConstants());
    }

    /** How {@code plan}'s program draws what is its own. */
    public static PackPipelines.VertexVariant records(PackProgramPlan plan) {
        return new Records(LodProgram.forName(plan.name()) == LodProgram.GENERIC);
    }

    /**
     * A pack's dh_* program, its stages compiled here, on any thread; the render thread creates the pipeline.
     *
     * @throws RuntimeException when the program does not build
     */
    public static Supplier<? extends PackPipelines.RoutedPipeline> compile(PackProgramPlan plan,
            PackAdvancedResourcePlan advancedResources, PackStorageBufferOwner storageOwner) {
        return plan.familyAdapter().stage().shadowPass()
                ? PackPipelines.compileShadowVariant(plan, records(plan), advancedResources, storageOwner)
                : PackPipelines.compileTerrainVariant(plan, records(plan), advancedResources, storageOwner);
    }

    /** Records for the next publish that the program {@code name} did not build. */
    public static void recordUnbuilt(String name, RuntimeException failure) {
        PackPipelines.recordBuildFailure(name, name, failure);
    }

    /** The descriptors of {@code pipeline}'s quad or box records, block models and origins, in that order. */
    public static List<UBO> buffers(GraphicsPipeline pipeline) {
        return buffers(pipeline.getBuffers());
    }

    /** Of all of a pipeline's buffers, which are in binding order; these have the highest bindings. */
    static List<UBO> buffers(List<UBO> all) {
        return all.subList(all.size() - LodStages.BUFFERS, all.size());
    }
}
