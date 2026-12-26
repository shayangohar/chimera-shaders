// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which of Create's batches wait when they are drawn ahead of the deferred passes, as Colorwheel has them. */
final class PackBatchesTest {
    @Test
    void onlyWhatBlendsOverTheLitWorldWaits() {
        for (IrisTransparency kind : IrisTransparency.values()) {
            for (boolean separates : new boolean[] {true, false}) {
                assertTrue(PackBatches.waits(true, kind, separates), "the water program reads the lit world");
            }
            assertFalse(PackBatches.waits(false, kind, false), "the deferred passes light " + kind + " too");
            assertEquals(!kind.drawsBeforeDeferred(), PackBatches.waits(false, kind, true),
                    kind + " in a pack that separates entity draws");
        }
    }
}
