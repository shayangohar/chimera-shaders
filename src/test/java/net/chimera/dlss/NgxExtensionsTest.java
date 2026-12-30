// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Set;
import net.chimera.dlss.NgxExtensions.Gap;
import org.junit.jupiter.api.Test;

/** What the device is made with for DLSS, and what becomes of a DLSS that wants more. */
final class NgxExtensionsTest {
    private static final List<String> KNOWN = List.of("VK_NV_a", "VK_NV_b");

    @Test
    void theDeviceIsAskedOnlyForWhatItOffers() {
        assertEquals(KNOWN, NgxExtensions.toEnable(KNOWN, List.of(), name -> true));
        assertEquals(List.of("VK_NV_b"), NgxExtensions.toEnable(KNOWN, List.of("VK_NV_c"), "VK_NV_b"::equals),
                "another card, or a file from another PC");
        assertEquals(List.of("VK_NV_a", "VK_NV_b", "VK_NV_c"),
                NgxExtensions.toEnable(KNOWN, List.of("VK_NV_b", "VK_NV_c"), name -> true));
    }

    /** One restart at most, as the next launch asks for all that was lacking and on offer. */
    @Test
    void aLaterDlssTakesOneRestart() {
        Set<String> enabled = Set.copyOf(KNOWN);
        assertEquals(Gap.NONE, NgxExtensions.gap(NgxExtensions.lacking(KNOWN, enabled), name -> false));
        List<String> wants = List.of("VK_NV_a", "VK_NV_c");
        List<String> lacking = NgxExtensions.lacking(wants, enabled);
        assertEquals(List.of("VK_NV_c"), lacking);
        assertEquals(Gap.UNTIL_RESTART, NgxExtensions.gap(lacking, name -> true));
        Set<String> next = Set.copyOf(NgxExtensions.toEnable(KNOWN, lacking, name -> true));
        assertEquals(Gap.NONE, NgxExtensions.gap(NgxExtensions.lacking(wants, next), name -> true));
    }

    @Test
    void whatTheDriverLacksNeedsANewerOne() {
        List<String> lacking = List.of("VK_NV_c", "VK_NV_d");
        assertEquals(Gap.DRIVER, NgxExtensions.gap(lacking, "VK_NV_c"::equals), "a restart would bring only one");
    }
}
