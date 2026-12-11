// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Buffers are written in device memory only where the device maps enough of it. */
final class GrownBufferTest {
    private static final long GIB = 1L << 30;
    // the types of an RTX 5080: host, device, host coherent, host cached, then device mapped through Resizable BAR
    private static final int[] REBAR_TYPES = {0, 1, 6, 14, 7};

    @Test
    void resizableBarIsWritten() {
        assertTrue(GrownBuffer.writable(REBAR_TYPES, new long[]{0, 16 * GIB, 0, 0, 16 * GIB}));
    }

    @Test
    void theSmallBarWindowIsNot() {
        assertFalse(GrownBuffer.writable(REBAR_TYPES, new long[]{0, 16 * GIB, 0, 0, 256L << 20}));
    }

    @Test
    void withoutMappedDeviceMemoryBuffersAreStaged() {
        assertFalse(GrownBuffer.writable(new int[]{1, 6, 14}, new long[]{16 * GIB, 0, 0}));
    }

    @Test
    void sharedMemoryIsWritten() {
        assertTrue(GrownBuffer.writable(new int[]{7, 15}, new long[]{8 * GIB, 8 * GIB}));
    }
}
