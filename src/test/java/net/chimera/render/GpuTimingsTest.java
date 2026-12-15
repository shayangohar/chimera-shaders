// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class GpuTimingsTest {
    private static final String[] PATHS = {"frame", "frame/world", "frame/world/shadow", "frame/world", "frame",
            "frame/present", "frame/present"};
    private static final boolean[] OPENS = {true, true, true, false, false, true, false};

    @Test
    void eachPassKeepsOnlyItsOwnTimeAndCountsItsOpens() {
        GpuTimings timings = new GpuTimings();
        // a tick is 1 ms: other 1 + 1, world 2 + 3, shadow 4, present 2
        long[] ticks = {0, 1, 3, 7, 10, 11, 13};
        timings.addFrame(ticks, PATHS, OPENS, new int[]{0, 3, 0, 2, 0, 0, 0}, ticks.length, 1e6, -1L);
        timings.addFrame(ticks, PATHS, OPENS, new int[ticks.length], ticks.length, 1e6, -1L);
        String report = timings.report("test", 1.0, 2);
        assertTrue(report.contains("2 frames in 1.0 s, 2 FPS (500.00 ms/frame), GPU 13.00 ms/frame"), report);
        assertRow(report, "     5.000  38.5%    1.0  world [2.5 draws/frame]");
        assertRow(report, "     4.000  30.8%    1.0    shadow");
        assertRow(report, "     2.000  15.4%    1.0  present");
        assertRow(report, "     2.000  15.4%    1.0  other");
    }

    @Test
    void aPassFirstSeenInALaterFramePrintsUnderItsParent() {
        GpuTimings timings = new GpuTimings();
        timings.addFrame(new long[]{0, 1, 2, 3, 4}, new String[]{"frame", "frame/world", "frame", "frame/present",
                "frame/present"}, new boolean[]{true, true, false, true, false}, new int[5], 5, 1e6, -1L);
        timings.addFrame(new long[]{0, 1, 2, 3, 4, 5}, new String[]{"frame", "frame/world", "frame/world/water",
                "frame/world", "frame/present", "frame/present"}, new boolean[]{true, true, true, false, true, false},
                new int[6], 6, 1e6, -1L);
        List<String> names = timings.report("test", 1.0, 2).lines().skip(3).map(String::strip)
                .map(line -> line.substring(line.lastIndexOf(' ') + 1)).toList();
        assertEquals(List.of("world", "water", "present", "other"), names);
    }

    @Test
    void aStepAcrossTheTimestampWrapCountsForward() {
        GpuTimings timings = new GpuTimings();
        long mask = (1L << 36) - 1;
        long[] ticks = {mask - 1, 2};
        timings.addFrame(ticks, new String[]{"frame", "frame"}, new boolean[]{true, false}, new int[2], 2, 1e6, mask);
        // 2^36 - 2 to 2 is four ticks
        assertRow(timings.report("test", 1.0, 1), "     4.000 100.0%    1.0  other");
    }

    @Test
    void aResetStartsAnEmptyWindow() {
        GpuTimings timings = new GpuTimings();
        long[] ticks = {0, 1, 3, 7, 10, 11, 13};
        timings.addFrame(ticks, PATHS, OPENS, new int[ticks.length], ticks.length, 1e6, -1L);
        timings.reset();
        assertEquals(0, timings.frames());
        assertFalse(timings.report("test", 1.0, 0).contains("world"));
    }

    @Test
    void opaqueTerrainReportsItsMeanCpuTimeOnlyOnceMeasured() {
        var times = new GpuTimings();
        times.addTerrain(500_000);
        times.addTerrain(100_000);
        String report = times.report("trial", 1, 2);
        assertTrue(report.contains("opaque terrain: CPU 0.300 ms"), report);
        times.reset();
        assertFalse(times.report("trial", 1, 0).contains("opaque terrain"));
    }

    private static void assertRow(String report, String row) {
        assertTrue(report.lines().anyMatch(line -> line.equals(row)), row + "\n" + report);
    }
}
