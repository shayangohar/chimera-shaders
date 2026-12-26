// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Which packs are taken to blend a mod's see-through entity into their picture, from the images each writes. */
final class SeeThroughEntitiesTest {
    private static final PackBlendPlan HOST = PackBlendPlan.empty();
    private static final PackBlendPlan OFF = new PackBlendPlan(PackBlendPlan.Mode.OFF, Map.of(), List.of());

    @Test
    void anEntityBlendsWhereItWritesThePictureWithBlendingOn() {
        assertTrue(PackPlan.blendsInto(HOST, List.of(0, 3, 6, 4), List.of(0, 3)), "Complementary");
        assertTrue(PackPlan.blendsInto(HOST, List.of(0), List.of(0, 1)), "BSL");
        assertFalse(PackPlan.blendsInto(HOST, List.of(1), List.of(3, 13)), "Photon, whose entities write packed data");
        assertFalse(PackPlan.blendsInto(OFF, List.of(1, 8, 15, 2), List.of(2, 7, 11, 14)), "Bliss");
        assertFalse(PackPlan.blendsInto(OFF, List.of(0, 4), List.of(0)), "the right image, but the pack turns it off");
    }

    /** A buffer's own directive wins over the program's. */
    @Test
    void theFirstImagesOwnDirectiveDecides() {
        var on = new PackBlendPlan.Mode(true, 6, 7, 1, 7);
        assertTrue(PackPlan.blendsInto(new PackBlendPlan(PackBlendPlan.Mode.OFF, Map.of(0, on), List.of()),
                List.of(0, 1), List.of(0)));
        assertFalse(PackPlan.blendsInto(new PackBlendPlan(on, Map.of(0, PackBlendPlan.Mode.OFF), List.of()),
                List.of(0, 1), List.of(0)));
    }
}
