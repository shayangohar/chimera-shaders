// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.lwjgl.system.MemoryUtil;

/** Memory the CPU writes for the GPU, grown by being replaced. */
public interface WrittenMemory {
    /** Makes room for {@code bytes}; true when the memory was replaced and holds nothing. */
    boolean ensure(long bytes);

    long address();

    /** Notes {@code bytes} written at {@code offset}, for memory that copies them over to the GPU's. */
    default void wrote(long offset, long bytes) {
    }

    /** Copies {@code bytes} from {@code from} to {@code offset}. */
    default void put(long from, long offset, long bytes) {
        MemoryUtil.memCopy(from, address() + offset, bytes);
        wrote(offset, bytes);
    }

    /** Gives the memory back once the frames using it are done. */
    default void free() {
    }
}
