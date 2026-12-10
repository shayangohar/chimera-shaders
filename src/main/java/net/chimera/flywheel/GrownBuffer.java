// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_INDEX_BUFFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT;

import net.vulkanmod.vulkan.memory.MemoryTypes;
import net.vulkanmod.vulkan.memory.UniformBuffer;

/** One of a frame slot's buffers in the game: mapped host memory, replaced by a larger buffer when outgrown. */
final class GrownBuffer implements SlotData.Buffer {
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
