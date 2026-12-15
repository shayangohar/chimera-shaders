// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * The GPU timer's pacing lines: how far apart the render thread starts frames, and how long it waits, by VulkanMod's
 * frame diagnostics, on upload fences before each submit, on an earlier frame's fence and the swapchain, and on
 * present; then how many chunk sections were built and uploaded.
 */
final class FramePacing {
    private long[] intervals = new long[512];
    private int count;
    private long uploadWait;
    private long frameWait;
    private long presentWait;
    private int waitFrames;
    private int uploadWaitFrames;
    private int chunksBuilt;
    private int chunksUploaded;
    private long chunkBytes;
    private final Map<String, Integer> fenceSources = new HashMap<>();

    synchronized void addInterval(long nanos) {
        if (count == intervals.length) intervals = Arrays.copyOf(intervals, count * 2);
        intervals[count++] = nanos;
    }

    synchronized void addWaits(long upload, long frame, long present) {
        waitFrames++;
        uploadWait += upload;
        frameWait += frame;
        presentWait += present;
        // a wait under 0.1 ms is a fence already signalled
        if (upload >= 100_000) uploadWaitFrames++;
    }

    synchronized void addChunks(int built, int uploaded, long bytes) {
        chunksBuilt += built;
        chunksUploaded += uploaded;
        chunkBytes += bytes;
    }

    synchronized void addFenceSource(String source) {
        fenceSources.merge(source, 1, Integer::sum);
    }

    synchronized String report() {
        StringBuilder out = new StringBuilder();
        if (count > 0) {
            long[] sorted = Arrays.copyOf(intervals, count);
            Arrays.sort(sorted);
            int worst = Math.max(1, count / 100);
            double worstMean = Arrays.stream(sorted, count - worst, count).average().orElse(0);
            out.append(String.format(Locale.ROOT,
                    "\n  pacing: median %.1f ms, 99th %.1f ms, worst %.1f ms; 1%% low %.0f FPS",
                    sorted[count / 2] / 1e6, sorted[Math.min(count - 1, count * 99 / 100)] / 1e6,
                    sorted[count - 1] / 1e6, 1e9 / worstMean));
        }
        if (waitFrames > 0) {
            out.append(String.format(Locale.ROOT,
                    "\n  render thread waits/frame: upload fences %.2f ms (%.0f%% of frames), earlier frame %.2f ms,"
                            + " present %.2f ms", uploadWait / 1e6 / waitFrames, 100.0 * uploadWaitFrames / waitFrames,
                    frameWait / 1e6 / waitFrames, presentWait / 1e6 / waitFrames));
        }
        if (chunksBuilt > 0 || chunksUploaded > 0) {
            out.append(String.format(Locale.ROOT, "\n  chunk sections: %d built, %d uploaded (%.1f MB)", chunksBuilt,
                    chunksUploaded, chunkBytes / 1048576.0));
        }
        if (!fenceSources.isEmpty()) {
            out.append("\n  upload fences from: ").append(fenceSources.entrySet().stream()
                    .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                    .map(entry -> entry.getKey() + " " + entry.getValue())
                    .collect(Collectors.joining(", ")));
        }
        return out.toString();
    }

    synchronized void reset() {
        count = 0;
        uploadWait = frameWait = presentWait = 0;
        waitFrames = uploadWaitFrames = 0;
        chunksBuilt = chunksUploaded = 0;
        chunkBytes = 0;
        fenceSources.clear();
    }
}
