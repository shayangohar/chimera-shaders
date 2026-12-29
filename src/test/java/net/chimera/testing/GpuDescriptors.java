// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.testing;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkSamplerCreateInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

import java.nio.LongBuffer;

import static net.chimera.testing.HeadlessVulkan.ok;
import static org.lwjgl.vulkan.VK10.*;

/** One descriptor set on a headless device, whose bindings take {@code types} in order, with its layout. */
public final class GpuDescriptors implements AutoCloseable {
    private final VkDevice device;
    private final int[] types;
    private long setLayout;
    private long pool;
    private long set;
    private long nearest;
    private long linear;

    /** {@code stages}: the VK_SHADER_STAGE bits that read the set. */
    public GpuDescriptors(HeadlessVulkan.Device gpu, int stages, int... types) {
        this.device = gpu.device();
        this.types = types.clone();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer handle = stack.mallocLong(1);
            VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(types.length, stack);
            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(types.length, stack);
            for (int binding = 0; binding < types.length; binding++) {
                bindings.get(binding).binding(binding).descriptorType(types[binding]).descriptorCount(1)
                        .stageFlags(stages);
                sizes.get(binding).type(types[binding]).descriptorCount(1);
            }
            ok(vkCreateDescriptorSetLayout(device,
                    VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pBindings(bindings), null, handle));
            setLayout = handle.get(0);
            ok(vkCreateDescriptorPool(device,
                    VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(1).pPoolSizes(sizes), null,
                    handle));
            pool = handle.get(0);
            ok(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                    .descriptorPool(pool).pSetLayouts(stack.longs(setLayout)), handle));
            set = handle.get(0);
            nearest = sampler(stack, handle, VK_FILTER_NEAREST);
            linear = sampler(stack, handle, VK_FILTER_LINEAR);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    private long sampler(MemoryStack stack, LongBuffer handle, int filter) {
        ok(vkCreateSampler(device, VkSamplerCreateInfo.calloc(stack).sType$Default()
                .magFilter(filter).minFilter(filter)
                .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE), null, handle));
        return handle.get(0);
    }

    public long setLayout() {
        return setLayout;
    }

    public long set() {
        return set;
    }

    /** Points {@code binding} at {@code image}'s view in {@code imageLayout}, through a nearest, clamped sampler. */
    public void writeImage(int binding, GpuImage image, int imageLayout) {
        writeImage(binding, image, imageLayout, false);
    }

    /** The same, or through a linear one. */
    public void writeImage(int binding, GpuImage image, int imageLayout, boolean smooth) {
        long sampler = smooth ? linear : nearest;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorImageInfo.Buffer info = VkDescriptorImageInfo.calloc(1, stack).imageView(image.view)
                    .sampler(types[binding] == VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER ? sampler : VK_NULL_HANDLE)
                    .imageLayout(imageLayout);
            vkUpdateDescriptorSets(device, write(stack, binding).pImageInfo(info), null);
        }
    }

    /** Points {@code binding} at another owner's {@code view}, through a nearest, clamped sampler. */
    public void writeView(int binding, long view, int imageLayout) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            vkUpdateDescriptorSets(device, write(stack, binding).pImageInfo(VkDescriptorImageInfo.calloc(1, stack)
                    .imageView(view).sampler(nearest).imageLayout(imageLayout)), null);
        }
    }

    /** Points {@code binding} at all of {@code buffer}. */
    public void writeBuffer(int binding, HostBuffer buffer) {
        writeBuffer(binding, buffer, VK_WHOLE_SIZE);
    }

    /** Points {@code binding} at the first {@code range} bytes of {@code buffer}; a dynamic binding moves it. */
    public void writeBuffer(int binding, HostBuffer buffer, long range) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorBufferInfo.Buffer info = VkDescriptorBufferInfo.calloc(1, stack).buffer(buffer.buffer)
                    .range(range);
            vkUpdateDescriptorSets(device, write(stack, binding).pBufferInfo(info), null);
        }
    }

    private VkWriteDescriptorSet.Buffer write(MemoryStack stack, int binding) {
        VkWriteDescriptorSet.Buffer write = VkWriteDescriptorSet.calloc(1, stack);
        write.get(0).sType$Default().dstSet(set).dstBinding(binding).descriptorCount(1)
                .descriptorType(types[binding]);
        return write;
    }

    @Override
    public void close() {
        if (nearest != 0) vkDestroySampler(device, nearest, null);
        if (linear != 0) vkDestroySampler(device, linear, null);
        if (pool != 0) vkDestroyDescriptorPool(device, pool, null);
        if (setLayout != 0) vkDestroyDescriptorSetLayout(device, setLayout, null);
    }
}
