// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.vulkanmod.render.vertex.TerrainRenderType;

import java.util.Locale;

/** For the GPU timer's report: the render thread's time on terrain layers, by step, and what it drew. */
public final class TerrainCpu {
    public enum Step {
        SECTIONS("choosing sections"), COMMANDS("commands"), COPY("copy"), CALLS("draw calls");

        private final String label;

        Step(String label) {
            this.label = label;
        }
    }

    private enum View { OPAQUE, TRANSLUCENT, SHADOW }

    static final class Totals {
        final long[] steps = new long[Step.values().length];
        /** Whole layers, their steps included but for the choice of sections, which comes before any. */
        long layers;
        long sections;
        long commands;
        long calls;

        /** Means over {@code frames}. */
        String line(String name, int frames) {
            long chosen = steps[Step.SECTIONS.ordinal()];
            StringBuilder out = new StringBuilder(String.format(Locale.ROOT, "\n  %s terrain: CPU %.3f ms (", name,
                    ms(layers + chosen, frames)));
            long state = layers + chosen;
            for (Step step : Step.values()) {
                long nanos = steps[step.ordinal()];
                state -= nanos;
                if (step == Step.SECTIONS && nanos == 0) continue;
                out.append(String.format(Locale.ROOT, "%s %.3f, ", step.label, ms(nanos, frames)));
            }
            return out.append(String.format(Locale.ROOT, "state %.3f); %.0f sections, %.0f commands, %.0f draw calls",
                    ms(state, frames), (double) sections / frames, (double) commands / frames,
                    (double) calls / frames)).toString();
        }
    }

    private static final Totals[] VIEWS = new Totals[View.values().length];
    /** The open layer's; null between layers. */
    private static Totals open;
    private static long opened;
    private static long graphNanos;
    private static int graphWalks;
    /** One frame's of the window, as counting it takes a while. */
    private static ShadowSectionQueue.Tally shadowTally;

    static {
        reset();
    }

    private TerrainCpu() {}

    public static void begin(TerrainRenderType type) {
        if (!GpuTimer.ENABLED) return;
        boolean opaque = type != TerrainRenderType.TRANSLUCENT && type != TerrainRenderType.TRIPWIRE;
        open = VIEWS[(shadow() ? View.SHADOW : opaque ? View.OPAQUE : View.TRANSLUCENT).ordinal()];
        opened = System.nanoTime();
    }

    public static void end() {
        if (open == null) return;
        open.layers += System.nanoTime() - opened;
        open = null;
    }

    private static boolean shadow() {
        return ChimeraRenderer.shadowPassActive() || ShadowSectionQueue.active();
    }

    /** The time, or 0 with the timer off. */
    public static long now() {
        return GpuTimer.ENABLED ? System.nanoTime() : 0;
    }

    /** Adds the time since {@code since} to the open layer's {@code step}, and returns now. */
    public static long step(Step step, long since) {
        if (!GpuTimer.ENABLED || open == null) return 0;
        long now = System.nanoTime();
        open.steps[step.ordinal()] += now - since;
        return now;
    }

    /** One area's draws in the open layer: a command is one indexed draw, and an indirect call takes many. */
    public static void drew(int sections, int commands, int calls) {
        if (!GpuTimer.ENABLED || open == null) return;
        open.sections += sections;
        open.commands += commands;
        open.calls += calls;
    }

    /** The shadow pass chose its sections, before any layer. */
    static void choseSections(long since) {
        if (GpuTimer.ENABLED) VIEWS[View.SHADOW.ordinal()].steps[Step.SECTIONS.ordinal()] += System.nanoTime() - since;
    }

    /** VulkanMod walked its section graph for the main view. */
    public static void walkedGraph(long nanos) {
        graphNanos += nanos;
        graphWalks++;
    }

    static void reset() {
        for (int i = 0; i < VIEWS.length; i++) VIEWS[i] = new Totals();
        open = null;
        graphNanos = 0;
        graphWalks = 0;
        shadowTally = null;
    }

    static boolean wantsShadowTally() {
        return GpuTimer.ENABLED && shadowTally == null;
    }

    static void tallyShadow(ShadowSectionQueue.Tally tally) {
        shadowTally = tally;
    }

    static String line(ShadowSectionQueue.Tally tally) {
        return String.format(Locale.ROOT, "\n  shadow cuts, in one frame: %d of %d sections drawn, %d shade nothing in"
                        + " view; %.2fM of their %.2fM opaque quads drawn, %.2fM turned from the light",
                tally.drawn(), tally.sections(), tally.sections() - tally.drawn(), tally.facing() / 1e6,
                tally.quads() / 1e6, (tally.quads() - tally.facing()) / 1e6);
    }

    /** A line for each view drawn and one for the graph, as means over {@code frames}. */
    static String report(int frames) {
        if (frames <= 0) return "";
        StringBuilder out = new StringBuilder();
        for (View view : View.values()) {
            Totals totals = VIEWS[view.ordinal()];
            if (totals.layers > 0) out.append(totals.line(view.name().toLowerCase(Locale.ROOT), frames));
        }
        if (shadowTally != null) out.append(line(shadowTally));
        if (graphWalks > 0) {
            out.append(String.format(Locale.ROOT, "\n  section graph: CPU %.3f ms, walked in %.0f%% of frames",
                    ms(graphNanos, frames), 100.0 * graphWalks / frames));
        }
        return out.toString();
    }

    private static double ms(long nanos, int frames) {
        return nanos / 1e6 / frames;
    }
}
