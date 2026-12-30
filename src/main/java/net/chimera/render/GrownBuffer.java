// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_INDEX_BUFFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT;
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
import net.vulkanmod.vulkan.memory.MemoryType;
import net.vulkanmod.vulkan.memory.MemoryTypes;
import net.vulkanmod.vulkan.memory.UniformBuffer;
import org.lwjgl.vulkan.VkMemoryHeap;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A buffer the GPU reads every draw, replaced by a larger one when outgrown. Its copy lies in device memory: written
 * there by the CPU where the device maps enough of it (Resizable BAR), or else written to host memory and staged over
 * by {@link #upload}.
 */
public final class GrownBuffer implements WrittenMemory {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    /** Stages every buffer, as without Resizable BAR, to try that path on a GPU with it. */
    private static final String IGNORE_RESIZABLE_BAR = "chimera.flywheel.ignoreResizableBar";
    private static final int WRITABLE_DEVICE_MEMORY = VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT
            | VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
    /** Less than this is the 256 MB window a GPU without Resizable BAR maps, too little to fill. */
    private static final long LEAST_WRITABLE_HEAP = 1L << 30;
    private static final int USAGE = VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
            | VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_INDEX_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_SRC_BIT
            | VK_BUFFER_USAGE_TRANSFER_DST_BIT | VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT;
    /** Whether buffers are written in device memory; null until the device is asked. */
    private static Boolean direct;

    private final boolean staged;
    /** What the CPU writes: the GPU's copy itself, or host memory when staged. */
    private Bound written;
    /** The GPU's copy when staged. */
    private Bound copy;
    private long dirtyFrom = Long.MAX_VALUE;
    private long dirtyTo;

    /** Written in device memory where the device maps enough of it, else staged. */
    public GrownBuffer() {
        this(!direct());
    }

    /** Unstaged, the GPU reads host memory where the device does not map enough of its own. */
    public GrownBuffer(boolean staged) {
        this.staged = staged;
    }

    /**
     * A uniform buffer, since VulkanMod binds buffer descriptors from those, that may also serve as a storage,
     * vertex, index, transfer or indirect buffer. VulkanMod never grows it: its capacity check would replace it with
     * an empty one.
     */
    private static class Bound extends UniformBuffer {
        Bound(int size, MemoryType type) {
            super(size, type);
        }

        /** Runs from the superclass constructor. */
        @Override
        protected void createBuffer(int size) {
            this.usage = USAGE;
            super.createBuffer(size);
        }

        @Override
        public void checkCapacity(int size) {
        }

        /** VulkanMod binds a buffer that is not its own from the bytes it calls used. */
        void offset(int bytes) {
            this.usedBytes = bytes;
        }
    }

    /** Device memory the CPU maps, with the type kept as host memory for VulkanMod's mapping and freeing. */
    private static final class MappedDevice extends Bound {
        MappedDevice(int size) {
            super(size, MemoryTypes.HOST_MEM);
        }

        @Override
        protected void createBuffer(int size) {
            this.usage = USAGE;
            MemoryManager memory = MemoryManager.getInstance();
            memory.createBuffer(this, size, usage, WRITABLE_DEVICE_MEMORY);
            this.data = memory.Map(this.allocation);
        }
    }

    /**
     * A buffer that never grows, freed by {@link UniformBuffer#freeBuffer}. The CPU writes it from
     * {@link UniformBuffer#getPointer} unless it lies in device memory that is not {@link #direct}.
     *
     * @throws RuntimeException when the memory can't be had
     */
    public static UniformBuffer fixed(int bytes, boolean deviceMemory) {
        if (deviceMemory && direct()) return new MappedDevice(bytes);
        return new Bound(bytes, deviceMemory ? MemoryTypes.GPU_MEM : MemoryTypes.HOST_MEM);
    }

    /** Whether buffers are written in device memory; the device is asked once. */
    public static boolean direct() {
        if (direct == null) {
            direct = !Boolean.getBoolean(IGNORE_RESIZABLE_BAR) && writable(DeviceManager.memoryProperties);
            LOGGER.info("[chimera] instance, ship, LOD and sprite buffers {}", direct ? "written in device memory"
                    : "staged to device memory");
        }
        return direct;
    }

    private static boolean writable(VkPhysicalDeviceMemoryProperties memory) {
        if (memory == null) return false;
        int count = memory.memoryTypeCount();
        int[] flags = new int[count];
        long[] heaps = new long[count];
        for (int i = 0; i < count; i++) {
            flags[i] = memory.memoryTypes(i).propertyFlags();
            VkMemoryHeap heap = memory.memoryHeaps(memory.memoryTypes(i).heapIndex());
            heaps[i] = (heap.flags() & VK_MEMORY_HEAP_DEVICE_LOCAL_BIT) != 0 ? heap.size() : 0;
        }
        return writable(flags, heaps);
    }

    /**
     * Whether a memory type has {@link #WRITABLE_DEVICE_MEMORY} in a device-local heap of at least
     * {@link #LEAST_WRITABLE_HEAP} bytes; {@code deviceHeaps} is 0 for a type outside device memory.
     */
    static boolean writable(int[] typeFlags, long[] deviceHeaps) {
        for (int i = 0; i < typeFlags.length; i++) {
            if ((typeFlags[i] & WRITABLE_DEVICE_MEMORY) == WRITABLE_DEVICE_MEMORY
                    && deviceHeaps[i] >= LEAST_WRITABLE_HEAP) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean ensure(long bytes) {
        if (written != null && written.getBufferSize() >= bytes) return false;
        // half as much again, so steady growth replaces the buffer rarely
        int size = Math.toIntExact(bytes + bytes / 2);
        Bound replacement = staged || !direct() ? new Bound(size, MemoryTypes.HOST_MEM) : new MappedDevice(size);
        Bound replacementCopy = staged ? new Bound(size, MemoryTypes.GPU_MEM) : null;
        free();
        written = replacement;
        copy = replacementCopy;
        return true;
    }

    @Override
    public long address() {
        return written.getPointer() - written.getUsedBytes();
    }

    @Override
    public void wrote(long offset, long bytes) {
        if (!staged || bytes <= 0) return;
        dirtyFrom = Math.min(dirtyFrom, offset);
        dirtyTo = Math.max(dirtyTo, offset + bytes);
    }

    /** Copies what was written since the last upload to the GPU's copy, when staged. */
    public void upload(Uploads uploads) {
        if (dirtyTo <= dirtyFrom) return;
        uploads.copy(written.getId(), dirtyFrom, copy.getId(), dirtyFrom, dirtyTo - dirtyFrom);
        dirtyFrom = Long.MAX_VALUE;
        dirtyTo = 0;
    }

    /** Where in the buffer VulkanMod points a descriptor bound from it next. */
    public void offset(int bytes) {
        bound().offset(bytes);
    }

    /** The buffer as VulkanMod's descriptors and raw binds take it; null before the first {@link #ensure}. */
    public UniformBuffer buffer() {
        return bound();
    }

    private Bound bound() {
        return staged ? copy : written;
    }

    /** VulkanMod destroys the buffers once this frame slot comes round again. */
    @Override
    public void free() {
        if (written != null) written.freeBuffer();
        if (copy != null) copy.freeBuffer();
        written = null;
        copy = null;
        dirtyFrom = Long.MAX_VALUE;
        dirtyTo = 0;
    }
}
