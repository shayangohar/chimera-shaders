// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.testing;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import static net.chimera.testing.HeadlessVulkan.ok;
import static org.lwjgl.vulkan.VK10.*;

/** One compute pipeline on a headless device, with one descriptor set whose bindings take {@code types} in order. */
public final class GpuCompute implements AutoCloseable {
    private final VkDevice device;
    private GpuDescriptors descriptors;
    private long shader;
    private long layout;
    private long pipeline;

    public GpuCompute(HeadlessVulkan.Device gpu, ByteBuffer code, int... types) {
        this.device = gpu.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer handle = stack.mallocLong(1);
            ok(vkCreateShaderModule(device, VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(code), null,
                    handle));
            shader = handle.get(0);
            descriptors = new GpuDescriptors(gpu, VK_SHADER_STAGE_COMPUTE_BIT, types);
            ok(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                    .pSetLayouts(stack.longs(descriptors.setLayout())), null, handle));
            layout = handle.get(0);
            VkComputePipelineCreateInfo.Buffer info = VkComputePipelineCreateInfo.calloc(1, stack).sType$Default()
                    .layout(layout);
            info.stage().sType$Default().stage(VK_SHADER_STAGE_COMPUTE_BIT).module(shader).pName(stack.UTF8("main"));
            ok(vkCreateComputePipelines(device, VK_NULL_HANDLE, info, null, handle));
            pipeline = handle.get(0);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    /** Points {@code binding} at {@code image}'s view in {@code imageLayout}, through a nearest, clamped sampler. */
    public void writeImage(int binding, GpuImage image, int imageLayout) {
        descriptors.writeImage(binding, image, imageLayout);
    }

    /** Points {@code binding} at all of {@code buffer}. */
    public void writeBuffer(int binding, HostBuffer buffer) {
        descriptors.writeBuffer(binding, buffer);
    }

    public void dispatch(VkCommandBuffer command, int groupsX, int groupsY) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            vkCmdBindPipeline(command, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
            vkCmdBindDescriptorSets(command, VK_PIPELINE_BIND_POINT_COMPUTE, layout, 0,
                    stack.longs(descriptors.set()), null);
            vkCmdDispatch(command, groupsX, groupsY, 1);
        }
    }

    @Override
    public void close() {
        if (pipeline != 0) vkDestroyPipeline(device, pipeline, null);
        if (layout != 0) vkDestroyPipelineLayout(device, layout, null);
        if (descriptors != null) descriptors.close();
        if (shader != 0) vkDestroyShaderModule(device, shader, null);
    }
}
