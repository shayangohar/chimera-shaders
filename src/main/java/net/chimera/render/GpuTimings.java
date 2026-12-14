// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Per-pass GPU time over a report window, from each frame's timestamps and the pass open between them. */
final class GpuTimings {
    private static final class Pass {
        double nanos;
        long opens;
        long draws;
    }

    private final Map<String, Pass> passes = new LinkedHashMap<>();
    private double gpuNanos;
    private int frames;
    private long terrainCpuNanos;
    private long terrainMoves;
    private long terrainFragments;
    private int terrainFrames;
    private int fragmentSamples;

    void addTerrain(long cpuNanos, int moves, long fragments) {
        if (cpuNanos == 0) return;
        terrainFrames++;
        terrainCpuNanos += cpuNanos;
        terrainMoves += moves;
        if (fragments < 0) return;
        fragmentSamples++;
        terrainFragments += fragments;
    }

    /**
     * Adds one frame: {@code paths[i]} is the pass open from timestamp {@code i} to the next, opened at
     * {@code i} when {@code opens[i]}. Ticks wrap at the queue's valid bits, so each step is masked.
     */
    void addFrame(long[] ticks, String[] paths, boolean[] opens, int[] draws, int count,
                  double nanosPerTick, long mask) {
        if (count < 2) return;
        for (int i = 0; i + 1 < count; i++) {
            Pass pass = passes.computeIfAbsent(paths[i], path -> new Pass());
            pass.nanos += ((ticks[i + 1] - ticks[i]) & mask) * nanosPerTick;
            if (opens[i]) pass.opens++;
            pass.draws += draws[i];
        }
        gpuNanos += ((ticks[count - 1] - ticks[0]) & mask) * nanosPerTick;
        frames++;
    }

    int frames() {
        return frames;
    }

    /** Each pass's own GPU time per frame, under its parent; time outside every pass is other. */
    String report(String heading, double seconds, int frameStarts) {
        double gpuMs = frames > 0 ? gpuNanos / frames / 1e6 : 0;
        StringBuilder out = new StringBuilder("[chimera] GPU timer: ").append(heading);
        double frameMs = frameStarts > 0 ? seconds * 1000 / frameStarts : 0;
        out.append(String.format(Locale.ROOT, "\n  %d frames in %.1f s, %.0f FPS (%.2f ms/frame), GPU %.2f ms/frame",
                frameStarts, seconds, frameStarts / seconds, frameMs, gpuMs));
        out.append(String.format(Locale.ROOT, "\n  %8s %6s %6s  %s", "self ms", "share", "calls", "pass"));
        Map<String, List<String>> children = new LinkedHashMap<>();
        for (String path : passes.keySet()) {
            children.computeIfAbsent(parent(path), parent -> new ArrayList<>()).add(path);
        }
        List<String> order = new ArrayList<>();
        addSubtree(GpuPassStack.ROOT, children, order);
        for (String path : order) row(out, path, path.substring(path.lastIndexOf('/') + 1), gpuMs);
        if (passes.containsKey(GpuPassStack.ROOT)) row(out, GpuPassStack.ROOT, "other", gpuMs);
        if (terrainFrames > 0) {
            out.append(String.format(Locale.ROOT, "\n  opaque terrain: CPU %.3f ms, %.1f moves, ",
                    terrainCpuNanos / 1e6 / terrainFrames, (double) terrainMoves / terrainFrames));
            out.append(fragmentSamples > 0 ? Math.round((double) terrainFragments / fragmentSamples) : "n/a");
            out.append(" fragment invocations/frame (samples=").append(fragmentSamples).append(')');
        }
        return out.toString();
    }

    void reset() {
        passes.clear();
        gpuNanos = 0;
        frames = 0;
        terrainCpuNanos = terrainMoves = terrainFragments = 0;
        terrainFrames = fragmentSamples = 0;
    }

    private static void addSubtree(String path, Map<String, List<String>> children, List<String> order) {
        for (String child : children.getOrDefault(path, List.of())) {
            order.add(child);
            addSubtree(child, children, order);
        }
    }

    private void row(StringBuilder out, String path, String name, double gpuMs) {
        Pass pass = passes.get(path);
        double ms = frames > 0 ? pass.nanos / frames / 1e6 : 0;
        int depth = Math.max(0, (int) path.chars().filter(c -> c == '/').count() - 1);
        out.append(String.format(Locale.ROOT, "\n  %8.3f %5.1f%% %6.1f  %s%s", ms, gpuMs > 0 ? 100 * ms / gpuMs : 0,
                frames > 0 ? (double) pass.opens / frames : 0, "  ".repeat(depth), name));
        if (pass.draws > 0) out.append(String.format(Locale.ROOT, " [%.1f draws/frame]", (double) pass.draws / frames));
    }

    private static String parent(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? null : path.substring(0, slash);
    }
}
