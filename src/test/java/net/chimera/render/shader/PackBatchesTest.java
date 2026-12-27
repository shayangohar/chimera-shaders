// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which of Create's batches wait when they are drawn ahead of the deferred passes. */
final class PackBatchesTest {
    @Test
    void onlyWhatBlendsOverTheLitWorldWaits() {
        for (IrisTransparency kind : IrisTransparency.values()) {
            for (boolean blends : new boolean[] {true, false}) {
                assertTrue(PackBatches.waits(true, kind, blends), "the water program reads the lit world");
            }
            assertFalse(PackBatches.waits(false, kind, false), "a pack that makes " + kind + " solid has to light it");
            assertEquals(!kind.drawsBeforeDeferred(), PackBatches.waits(false, kind, true),
                    kind + " in a pack that blends entities");
        }
    }
}
