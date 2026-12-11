// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_INDEX_BUFFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_TRANSFER_SRC_BIT;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_MEMORY_HEAP_DEVICE_LOCAL_BIT;
import static org.lwjgl.vulkan.VK10.VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
import static org.lwjgl.vulkan.VK10.VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT;

import net.vulkanmod.vulkan.device.DeviceManager;
import net.vulkanmod.vulkan.memory.MemoryManager;
import net.vulkanmod.vulkan.memory.MemoryTypes;
import net.vulkanmod.vulkan.memory.UniformBuffer;
import org.lwjgl.vulkan.VkMemoryHeap;
import org.lwjgl.vulkan.VkMemoryType;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;

/**
 * One of a frame slot's buffers in the game, mapped, replaced by a larger buffer when outgrown. The GPU reads it every
 * draw, so it lies in device memory the CPU can write where there is enough (Resizable BAR), not across PCIe.
 */
final class GrownBuffer implements SlotData.Buffer {
    static final int WRITABLE_DEVICE_MEMORY = VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT
            | VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
    /** Less than this is the 256 MB window a GPU without Resizable BAR maps, too little to fill. */
    static final long LEAST_WRITABLE_HEAP = 1L << 30;
    /** {@link #WRITABLE_DEVICE_MEMORY}, or 0 for VulkanMod's host memory; -1 until the device is asked. */
    private static int chosen = -1;

    private Mapped buffer;

    /**
     * A uniform buffer, since VulkanMod binds buffer descriptors from those, that may also serve as a storage,
     * vertex or index buffer. VulkanMod never grows it: its capacity check would replace it with an empty one.
     */
    private static final class Mapped extends UniformBuffer {
        Mapped(int size) {
            super(size, MemoryTypes.HOST_MEM);
        }

        /** Runs from the superclass constructor. */
        @Override
        protected void createBuffer(int size) {
            this.usage = VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
                    | VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_INDEX_BUFFER_BIT;
            if (properties() == 0) {
                super.createBuffer(size);
                return;
            }
            // as VulkanMod's own mappable memory does, with the type kept as host memory for its mapping and freeing
            MemoryManager memory = MemoryManager.getInstance();
            memory.createBuffer(this, size,
                    usage | VK_BUFFER_USAGE_TRANSFER_SRC_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT, properties());
            this.data = memory.Map(this.allocation);
        }

        @Override
        public void checkCapacity(int size) {
        }

        /** VulkanMod binds a buffer that is not its own from the bytes it calls used. */
        void offset(int bytes) {
            this.usedBytes = bytes;
        }
    }

    private static int properties() {
        if (chosen < 0) chosen = properties(DeviceManager.memoryProperties);
        return chosen;
    }

    private static int properties(VkPhysicalDeviceMemoryProperties memory) {
        if (memory == null) return 0;
        int count = memory.memoryTypeCount();
        int[] flags = new int[count];
        long[] heaps = new long[count];
        for (int i = 0; i < count; i++) {
            VkMemoryType type = memory.memoryTypes(i);
            VkMemoryHeap heap = memory.memoryHeaps(type.heapIndex());
            flags[i] = type.propertyFlags();
            heaps[i] = (heap.flags() & VK_MEMORY_HEAP_DEVICE_LOCAL_BIT) != 0 ? heap.size() : 0;
        }
        return properties(flags, heaps);
    }

    /**
     * {@link #WRITABLE_DEVICE_MEMORY} if a memory type has it in a device-local heap of at least
     * {@link #LEAST_WRITABLE_HEAP} bytes; {@code deviceHeaps} is 0 for a type outside device memory.
     */
    static int properties(int[] typeFlags, long[] deviceHeaps) {
        for (int i = 0; i < typeFlags.length; i++) {
            if ((typeFlags[i] & WRITABLE_DEVICE_MEMORY) == WRITABLE_DEVICE_MEMORY
                    && deviceHeaps[i] >= LEAST_WRITABLE_HEAP) {
                return WRITABLE_DEVICE_MEMORY;
            }
        }
        return 0;
    }

    @Override
    public boolean ensure(long bytes) {
        if (buffer != null && buffer.getBufferSize() >= bytes) return false;
        // half as much again, so steady growth replaces the buffer rarely
        Mapped replacement = new Mapped(Math.toIntExact(bytes + bytes / 2));
        free();
        buffer = replacement;
        return true;
    }

    @Override
    public long address() {
        return buffer.getPointer() - buffer.getUsedBytes();
    }

    /** Where in the buffer VulkanMod points a descriptor bound from it next. */
    void offset(int bytes) {
        buffer.offset(bytes);
    }

    /** The buffer as VulkanMod's descriptors and raw binds take it; null before the first {@link #ensure}. */
    UniformBuffer buffer() {
        return buffer;
    }

    /** VulkanMod destroys the buffer once this frame slot comes round again. */
    void free() {
        if (buffer != null) buffer.freeBuffer();
        buffer = null;
    }
}
