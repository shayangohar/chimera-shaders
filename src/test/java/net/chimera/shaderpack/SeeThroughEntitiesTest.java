// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import net.chimera.shaderpack.PackBlendPlan.Mode;
import org.junit.jupiter.api.Test;

/** Which packs blend a mod's see-through entity, with the blend directives and outputs of real ones. */
final class SeeThroughEntitiesTest {
    private static final Mode ON = new Mode(true, 6, 7, 1, 7);

    @Test
    void theFirstOutputsBlendDecides() {
        assertTrue(blends(null, Map.of(), 0, 3, 6, 4), "Complementary sets none, so the host's blend stays");
        assertTrue(blends(null, Map.of(1, Mode.OFF, 6, Mode.OFF), 0, 1, 6), "FastPBR keeps it for the lit colour");
        assertFalse(blends(Mode.OFF, Map.of(), 1), "Photon packs data into its only output");
        assertFalse(blends(Mode.OFF, Map.of(0, ON), 1, 0), "Noble's data comes first, though its other output blends");
        assertTrue(blends(Mode.OFF, Map.of(0, ON), 0, 1), "an output's own directive wins over the program's");
    }

    private static boolean blends(Mode program, Map<Integer, Mode> buffers, Integer... targets) {
        return PackPlan.firstOutputBlends(new PackBlendPlan(program, buffers, List.of()), List.of(targets));
    }
}
