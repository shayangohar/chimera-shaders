// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class TerrainCpuTest {
    @Test
    void aLineSplitsTheLayersTimeAndLeavesTheRestToState() {
        var totals = new TerrainCpu.Totals();
        totals.layers = 300_000;
        totals.steps[TerrainCpu.Step.COMMANDS.ordinal()] = 160_000;
        totals.steps[TerrainCpu.Step.COPY.ordinal()] = 20_000;
        totals.steps[TerrainCpu.Step.CALLS.ordinal()] = 40_000;
        totals.sections = 2_000;
        totals.commands = 3_000;
        totals.calls = 40;
        assertEquals("\n  opaque terrain: CPU 0.150 ms (commands 0.080, copy 0.010, draw calls 0.020, state 0.040);"
                + " 1000 sections, 1500 commands, 20 draw calls", totals.line("opaque", 2));
        // chosen before the layers begin
        totals.steps[TerrainCpu.Step.SECTIONS.ordinal()] = 100_000;
        assertEquals("\n  shadow terrain: CPU 0.200 ms (choosing sections 0.050, commands 0.080, copy 0.010,"
                + " draw calls 0.020, state 0.040); 1000 sections, 1500 commands, 20 draw calls",
                totals.line("shadow", 2));
    }

    @Test
    void theShadowLineSaysWhatEachCutLeftOut() {
        assertEquals("\n  shadow cuts, in one frame: 972 of 1876 sections drawn, 904 shade nothing in view;"
                + " 0.51M of their 0.72M opaque quads drawn, 0.21M turned from the light",
                TerrainCpu.line(new ShadowSectionQueue.Tally(1876, 972, 720_000, 510_000)));
    }
}
