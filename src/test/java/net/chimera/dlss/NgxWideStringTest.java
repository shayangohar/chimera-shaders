// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

/** NGX's wchar_t paths, whose width follows the platform's C compiler. */
final class NgxWideStringTest {
    @Test
    void windowsUsesTwoByteUnits() {
        assertArrayEquals(new byte[] {'C', 0, ':', 0, 0, 0}, Ngx.wideString("C:", false));
    }

    @Test
    void linuxUsesFourByteUnits() {
        assertArrayEquals(new byte[] {'/', 0, 0, 0, 'a', 0, 0, 0, 0, 0, 0, 0}, Ngx.wideString("/a", true));
    }

    /** A character outside the basic plane is a surrogate pair in two-byte units and one four-byte unit. */
    @Test
    void supplementaryCharacterWidth() {
        String clef = Character.toString(0x1D11E);
        assertArrayEquals(new byte[] {0x34, (byte) 0xD8, 0x1E, (byte) 0xDD, 0, 0}, Ngx.wideString(clef, false));
        assertArrayEquals(new byte[] {0x1E, (byte) 0xD1, 0x01, 0, 0, 0, 0, 0}, Ngx.wideString(clef, true));
    }
}
