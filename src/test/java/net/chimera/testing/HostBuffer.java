// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.testing;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkMemoryRequirements;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.LongBuffer;

import static net.chimera.testing.HeadlessVulkan.ok;
import static org.lwjgl.system.MemoryUtil.memByteBuffer;
import static org.lwjgl.vulkan.VK10.*;

/** A host-visible, mapped buffer to upload from or read back into. */
public final class HostBuffer implements AutoCloseable {
    private final VkDevice device;
    public final long buffer;
    private final long memory;
    /** In native byte order, as the GPU reads it. */
    public final ByteBuffer mapped;

    public HostBuffer(HeadlessVulkan.Device gpu, long bytes, int usage) {
        this.device = gpu.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer handle = stack.mallocLong(1);
            ok(vkCreateBuffer(device, VkBufferCreateInfo.calloc(stack).sType$Default().size(bytes).usage(usage)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE), null, handle));
            buffer = handle.get(0);
            VkMemoryRequirements requirements = VkMemoryRequirements.calloc(stack);
            vkGetBufferMemoryRequirements(device, buffer, requirements);
            memory = gpu.allocate(stack, requirements,
                    VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
            ok(vkBindBufferMemory(device, buffer, memory, 0));
            PointerBuffer pointer = stack.mallocPointer(1);
            ok(vkMapMemory(device, memory, 0, bytes, 0, pointer));
            mapped = memByteBuffer(pointer.get(0), (int) bytes).order(ByteOrder.nativeOrder());
        }
    }

    /** Makes the transfers recorded so far visible to the host, which a fence wait alone doesn't. */
    public static void hostReads(MemoryStack stack, VkCommandBuffer command) {
        vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_HOST_BIT, 0,
                VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                        .dstAccessMask(VK_ACCESS_HOST_READ_BIT), null, null);
    }

    @Override
    public void close() {
        vkUnmapMemory(device, memory);
        vkDestroyBuffer(device, buffer, null);
        vkFreeMemory(device, memory, null);
    }
}
