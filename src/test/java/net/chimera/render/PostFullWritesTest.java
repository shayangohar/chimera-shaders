// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.shaderpack.PackFlipPlan;
import net.chimera.shaderpack.PackFrameSchedulePlan;
import net.chimera.shaderpack.SpirvOutputWrites;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** PackPostChain's full writes: a plan's covered draw buffers the compiled module also stores to. */
class PostFullWritesTest {
    // composite draws colortex7 at location 0 and colortex2 at location 1, and covers both
    private static final PackFlipPlan.Step STEP = new PackFlipPlan.Step("composite",
            PackFrameSchedulePlan.PostWindow.LATE, 0, (1 << 7) | (1 << 2), List.of(7, 2), (1 << 7) | (1 << 2),
            (1 << 7) | (1 << 2));

    @Test
    void storedLocationsMapThroughTheDrawBuffers() {
        assertEquals(1 << 2, PackPostChain.writtenTargets(0b10, List.of(7, 2)));
        assertEquals(1 << 7, PackPostChain.writtenTargets(0b01, List.of(7, 2)));
        assertEquals((1 << 7) | (1 << 2), PackPostChain.writtenTargets(SpirvOutputWrites.ALL, List.of(7, 2)),
                "an unreadable module counts every location as written");
    }

    @Test
    void aStepWritesInFullWhatItCoversAndStores() {
        assertEquals(1 << 2, PackPostChain.fullWrites(STEP, 1 << 2), "an unstored location keeps its side");
        PackFlipPlan.Step blended = new PackFlipPlan.Step("composite", PackFrameSchedulePlan.PostWindow.LATE, 0,
                (1 << 7) | (1 << 2), List.of(7, 2), (1 << 7) | (1 << 2), 0);
        assertEquals(0, PackPostChain.fullWrites(blended, (1 << 7) | (1 << 2)), "a stored but uncovered target");
    }

    @Test
    void aStepWithoutAPipelinePassesEveryDrawBufferThrough() {
        PackFlipPlan.Step uncovered = new PackFlipPlan.Step("composite", PackFrameSchedulePlan.PostWindow.LATE, 0,
                (1 << 7) | (1 << 2), List.of(7, 2), (1 << 7) | (1 << 2), 0);
        assertEquals((1 << 7) | (1 << 2), PackPostChain.fullWrites(uncovered, null));
    }
}
