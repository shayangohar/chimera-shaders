// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.testing;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkSamplerCreateInfo;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import static net.chimera.testing.HeadlessVulkan.ok;
import static org.lwjgl.vulkan.VK10.*;

/** One compute pipeline on a headless device, with one descriptor set whose bindings take {@code types} in order. */
public final class GpuCompute implements AutoCloseable {
    private final VkDevice device;
    private final int[] types;
    private long shader;
    private long setLayout;
    private long layout;
    private long pipeline;
    private long pool;
    private long set;
    private long sampler;

    public GpuCompute(HeadlessVulkan.Device gpu, ByteBuffer code, int... types) {
        this.device = gpu.device();
        this.types = types.clone();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer handle = stack.mallocLong(1);
            ok(vkCreateShaderModule(device, VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(code), null,
                    handle));
            shader = handle.get(0);
            VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(types.length, stack);
            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(types.length, stack);
            for (int binding = 0; binding < types.length; binding++) {
                bindings.get(binding).binding(binding).descriptorType(types[binding]).descriptorCount(1)
                        .stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
                sizes.get(binding).type(types[binding]).descriptorCount(1);
            }
            ok(vkCreateDescriptorSetLayout(device,
                    VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pBindings(bindings), null, handle));
            setLayout = handle.get(0);
            ok(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                    .pSetLayouts(stack.longs(setLayout)), null, handle));
            layout = handle.get(0);
            VkComputePipelineCreateInfo.Buffer info = VkComputePipelineCreateInfo.calloc(1, stack).sType$Default()
                    .layout(layout);
            info.stage().sType$Default().stage(VK_SHADER_STAGE_COMPUTE_BIT).module(shader).pName(stack.UTF8("main"));
            ok(vkCreateComputePipelines(device, VK_NULL_HANDLE, info, null, handle));
            pipeline = handle.get(0);
            ok(vkCreateDescriptorPool(device,
                    VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(1).pPoolSizes(sizes), null,
                    handle));
            pool = handle.get(0);
            ok(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                    .descriptorPool(pool).pSetLayouts(stack.longs(setLayout)), handle));
            set = handle.get(0);
            ok(vkCreateSampler(device, VkSamplerCreateInfo.calloc(stack).sType$Default()
                    .magFilter(VK_FILTER_NEAREST).minFilter(VK_FILTER_NEAREST)
                    .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE), null, handle));
            sampler = handle.get(0);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    /** Points {@code binding} at {@code image}'s view in {@code imageLayout}, through a nearest, clamped sampler. */
    public void writeImage(int binding, GpuImage image, int imageLayout) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorImageInfo.Buffer info = VkDescriptorImageInfo.calloc(1, stack).imageView(image.view)
                    .sampler(types[binding] == VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER ? sampler : VK_NULL_HANDLE)
                    .imageLayout(imageLayout);
            vkUpdateDescriptorSets(device, write(stack, binding).pImageInfo(info), null);
        }
    }

    /** Points {@code binding} at all of {@code buffer}. */
    public void writeBuffer(int binding, HostBuffer buffer) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorBufferInfo.Buffer info = VkDescriptorBufferInfo.calloc(1, stack).buffer(buffer.buffer)
                    .range(VK_WHOLE_SIZE);
            vkUpdateDescriptorSets(device, write(stack, binding).pBufferInfo(info), null);
        }
    }

    private VkWriteDescriptorSet.Buffer write(MemoryStack stack, int binding) {
        VkWriteDescriptorSet.Buffer write = VkWriteDescriptorSet.calloc(1, stack);
        write.get(0).sType$Default().dstSet(set).dstBinding(binding).descriptorCount(1)
                .descriptorType(types[binding]);
        return write;
    }

    public void dispatch(VkCommandBuffer command, int groupsX, int groupsY) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            vkCmdBindPipeline(command, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
            vkCmdBindDescriptorSets(command, VK_PIPELINE_BIND_POINT_COMPUTE, layout, 0, stack.longs(set), null);
            vkCmdDispatch(command, groupsX, groupsY, 1);
        }
    }

    @Override
    public void close() {
        if (sampler != 0) vkDestroySampler(device, sampler, null);
        if (pool != 0) vkDestroyDescriptorPool(device, pool, null);
        if (pipeline != 0) vkDestroyPipeline(device, pipeline, null);
        if (layout != 0) vkDestroyPipelineLayout(device, layout, null);
        if (setLayout != 0) vkDestroyDescriptorSetLayout(device, setLayout, null);
        if (shader != 0) vkDestroyShaderModule(device, shader, null);
    }
}
