// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/** An instanced build is refused only where the device cannot bind its storage buffers. */
final class PackProgramTest {
    @Test
    void theDevicesLimitIsUnsigned() {
        assertDoesNotThrow(() -> PackProgram.checkStorageBuffers(8, 8));
        assertThrows(IllegalStateException.class, () -> PackProgram.checkStorageBuffers(9, 8));
        assertDoesNotThrow(() -> PackProgram.checkStorageBuffers(9, 0xFFFFFFFF), "a driver that reports no limit");
    }
}
