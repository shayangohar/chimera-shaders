// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static net.chimera.flywheel.GrownBuffer.WRITABLE_DEVICE_MEMORY;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** Slot buffers go to device memory the CPU writes only where there is room for them. */
final class GrownBufferTest {
    private static final long GIB = 1L << 30;
    // the types of an RTX 5080: host, device, host coherent, host cached, then device mapped through Resizable BAR
    private static final int[] REBAR_TYPES = {0, 1, 6, 14, 7};

    @Test
    void resizableBarTakesTheDeviceMemory() {
        assertEquals(WRITABLE_DEVICE_MEMORY,
                GrownBuffer.properties(REBAR_TYPES, new long[]{0, 16 * GIB, 0, 0, 16 * GIB}));
    }

    @Test
    void theSmallBarWindowKeepsHostMemory() {
        assertEquals(0, GrownBuffer.properties(REBAR_TYPES, new long[]{0, 16 * GIB, 0, 0, 256L << 20}));
    }

    @Test
    void withoutMappedDeviceMemoryHostMemoryStays() {
        assertEquals(0, GrownBuffer.properties(new int[]{1, 6, 14}, new long[]{16 * GIB, 0, 0}));
    }

    @Test
    void sharedMemoryCounts() {
        assertEquals(WRITABLE_DEVICE_MEMORY, GrownBuffer.properties(new int[]{7, 15}, new long[]{8 * GIB, 8 * GIB}));
    }
}
