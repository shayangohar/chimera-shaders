// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.shaderpack.PackFlipPlan;
import net.chimera.shaderpack.PackFrameSchedulePlan;
import net.chimera.shaderpack.PackProbe;
import net.chimera.shaderpack.PackProgramPlan;
import net.chimera.shaderpack.PackTargetGraphPlan;
import net.chimera.shaderpack.PassComputePlan;
import net.chimera.shaderpack.PostTargetPlan;
import net.chimera.shaderpack.TargetSpec;
import net.chimera.shaderpack.TargetStep;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.ToIntFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PostTargetSides against an Iris model, frame by frame. Every image holds a content token and every
 * draw composes onto it, so a wrong side, base, write-back or copy-back shows as a token the two
 * disagree on.
 */
final class FlipSidesTest {
    private static final List<PackFrameSchedulePlan.PostWindow> GROUPS = List.of(
            PackFrameSchedulePlan.PostWindow.BEGIN, PackFrameSchedulePlan.PostWindow.PREPARE,
            PackFrameSchedulePlan.PostWindow.EARLY, PackFrameSchedulePlan.PostWindow.LATE);

    /**
     * What a frame does beyond the plan; {@code stores} are per-pass colorimgN stores, {@code computeStores}
     * those of the computes run before a pass, and {@code mips} key final's under "final".
     */
    record Frame(Set<String> skipped, Set<Integer> world, Map<String, Set<Integer>> stores,
                 Map<String, Set<Integer>> mips, Map<String, Set<Integer>> computeStores) {
        Frame(Set<String> skipped, Set<Integer> world, Map<String, Set<Integer>> stores,
              Map<String, Set<Integer>> mips) {
            this(skipped, world, stores, mips, Map.of());
        }

        static Frame plain(Set<Integer> world) {
            return new Frame(Set.of(), world, Map.of(), Map.of());
        }
    }

    /** One pack's frames, run by both. */
    static final class Harness {
        private final PackFlipPlan plan;
        private final int allocated;
        private final int cleared;
        private final PostTargetSides sides;
        private final String[][] iris = new String[2][16];
        private final Map<PostTargetSides.Image, String> chimera = new HashMap<>();
        final List<String> mismatches = new ArrayList<>();
        /** What each step read, per target, in the last frame, as Iris saw it. */
        final Map<String, Map<Integer, String>> reads = new LinkedHashMap<>();
        /** What final read, per target, in the last frame. */
        final Map<Integer, String> finalReads = new HashMap<>();
        private int frame;
        private int irisState;
        /** The copies Chimera recorded, and those at the last frame start. */
        int copies;
        int frameStartCopies;
        int swaps;
        /** The content each image's mip chain was built from this frame. */
        private final Map<PostTargetSides.Image, String> mipSources = new HashMap<>();
        /** Mip chains built and kept in the last frame. */
        int mipBuilds;
        int mipsKept;
        /** Whether a covered draw buffer replaces its side's content (swapping). */
        private boolean coversReplace;
        private final PostTargetSides.Ops ops = new PostTargetSides.Ops() {
            @Override
            public void copy(PostTargetSides.Image from, PostTargetSides.Image to) {
                chimera.put(to, chimera.get(from));
                copies++;
            }

            @Override
            public void clear(PostTargetSides.Image image) {
                chimera.put(image, "clear" + image.target());
            }

            @Override
            public void swap(int target) {
                PostTargetSides.Image main = new PostTargetSides.Image(target, 0);
                PostTargetSides.Image alt = new PostTargetSides.Image(target, 1);
                String held = chimera.get(main);
                chimera.put(main, chimera.get(alt));
                chimera.put(alt, held);
                swaps++;
            }
        };

        Harness(PackFlipPlan plan, int allocated, int cleared) {
            this.plan = plan;
            this.allocated = allocated;
            this.cleared = cleared;
            this.sides = new PostTargetSides(plan, allocated, cleared);
        }

        static Harness of(PackTargetGraphPlan graph) {
            int allocated = 0;
            int cleared = 0;
            for (TargetSpec target : graph.targets()) {
                allocated |= 1 << target.index();
                if (target.clear()) cleared |= 1 << target.index();
            }
            return new Harness(graph.flips(), allocated, cleared);
        }

        /** Swaps sides where the plan proves it safe; a covered draw then replaces its side in both models. */
        Harness swapping() {
            return swapping(PackFlipPlan.Step::covers);
        }

        Harness swapping(ToIntFunction<PackFlipPlan.Step> fullWrites) {
            sides.confirmFullWrites(fullWrites);
            coversReplace = true;
            return this;
        }

        boolean swaps(int target) {
            return sides.swaps(target);
        }

        boolean overwrites(String program, int target) {
            return plan.steps().stream().anyMatch(step -> step.program().equals(program)
                    && sides.overwrites(step, target));
        }

        /** What a step's draw leaves on a side that held {@code held}. */
        private String drawn(PackFlipPlan.Step step, int target, String held) {
            String draw = ">" + step.program() + "@" + frame;
            return coversReplace && PackFlipPlan.flipped(step.covers(), target) ? draw : held + draw;
        }

        private boolean allocated(int target) {
            return (allocated & (1 << target)) != 0;
        }

        private boolean cleared(int target) {
            return (cleared & (1 << target)) != 0;
        }

        private static int side(int state, int target) {
            return PackFlipPlan.flipped(state, target) ? 1 : 0;
        }

        void run(Frame what) {
            openFrame();
            for (PackFrameSchedulePlan.PostWindow window : GROUPS) group(window, what);
            sides.enterFinal(ops);
            irisState = plan.finalState();
            check(irisState == sides.state(), "final state");
            for (int target : what.computeStores().getOrDefault("final", Set.of())) {
                if (!allocated(target)) continue;
                String stored = ">compute" + target + ":final@" + frame;
                iris[side(irisState, target)][target] += stored;
                PostTargetSides.Image image = sides.readGraph(target, true, ops);
                chimera.put(image, chimera.get(image) + stored);
            }
            for (int target : what.mips().getOrDefault("final", Set.of())) {
                if (allocated(target)) mip(target, iris[side(irisState, target)][target], "final");
            }
            for (int target = 0; target < 16; target++) {
                if (!allocated(target)) continue;
                String expected = iris[side(irisState, target)][target];
                finalReads.put(target, expected);
                check(expected.equals(chimera.get(sides.read(target))), "final reads colortex" + target
                        + ": iris " + expected + ", chimera " + chimera.get(sides.read(target)));
            }
            frame++;
        }

        /** Iris copies the last frame's flipped, uncleared targets back from alt, then clears; Chimera opens. */
        private void openFrame() {
            for (int target = 0; target < 16; target++) {
                if (!allocated(target)) continue;
                if (frame == 0 || cleared(target)) {
                    iris[0][target] = iris[1][target] = "clear" + target;
                } else if (PackFlipPlan.flipped(plan.finalState(), target)) {
                    iris[0][target] = iris[1][target];
                }
            }
            int before = copies;
            sides.beginFrame(ops);
            frameStartCopies = copies - before;
            if (frame == 0 || cleared(0)) chimera.put(new PostTargetSides.Image(0, PostTargetSides.HDR), "clear0");
            reads.clear();
            finalReads.clear();
            mipSources.clear();
            mipBuilds = 0;
            mipsKept = 0;
        }

        /**
         * One pass group, then the world it hands over to. Chimera opens a group with passes or
         * pre-flips, and always composite's, as PackPostChain does (windowDue).
         */
        private void group(PackFrameSchedulePlan.PostWindow window, Frame what) {
            List<PackFlipPlan.Step> steps = plan.steps().stream().filter(step -> step.window() == window).toList();
            boolean late = window == PackFrameSchedulePlan.PostWindow.LATE;
            boolean runs = late || PackPostChain.windowDue(!steps.isEmpty(), plan, window);
            irisState = plan.open(window);
            if (runs) sides.openWindow(window, ops);
            for (PackFlipPlan.Step step : steps) {
                boolean skipped = what.skipped().contains(step.program());
                Map<Integer, String> irisReads = irisStep(step, skipped, what);
                reads.put(step.program(), irisReads);
                if (!skipped) chimeraStep(step, irisReads, what);
            }
            if (late) return;
            irisState = plan.close(window);
            if (runs) sides.enterWorld(window, ops);
            if (window == PackFrameSchedulePlan.PostWindow.BEGIN) {
                horizon(what.world());
            } else {
                world(window, what.world());
            }
        }

        /**
         * Iris draws its horizon before the shadow and prepare passes, onto flippedAfterPrepare's
         * sides; Chimera draws it into the HDR image, which must stand in for that colortex0 side.
         */
        private void horizon(Set<Integer> targets) {
            if (!targets.contains(0) || !allocated(0)) return;
            String draw = ">horizon@" + frame;
            int side = side(plan.opaqueWorld(), 0);
            PostTargetSides.Image hdr = new PostTargetSides.Image(0, PostTargetSides.HDR);
            check(iris[side][0].equals(chimera.get(hdr)), "the horizon draws on colortex0's opaque-world side: iris "
                    + iris[side][0] + ", chimera " + chimera.get(hdr));
            iris[side][0] += draw;
            chimera.put(hdr, chimera.get(hdr) + draw);
        }

        /** Iris runs the pass; one Chimera does not run passes its input through. */
        private Map<Integer, String> irisStep(PackFlipPlan.Step step, boolean skipped, Frame what) {
            check(irisState == step.before(), step.program() + " opens on its plan state");
            if (!skipped) {
                for (int target : what.computeStores().getOrDefault(step.program(), Set.of())) {
                    if (allocated(target)) iris[side(irisState, target)][target] += computed(step, target);
                }
            }
            Map<Integer, String> seen = new HashMap<>();
            for (int target = 0; target < 16; target++) {
                if (allocated(target)) seen.put(target, iris[side(irisState, target)][target]);
            }
            for (int target : step.drawBuffers()) {
                if (!allocated(target)) continue;
                int write = 1 - side(irisState, target);
                iris[write][target] = skipped ? iris[1 - write][target]
                        : drawn(step, target, iris[write][target]);
            }
            if (!skipped) {
                for (int target : what.stores().getOrDefault(step.program(), Set.of())) {
                    iris[side(irisState, target)][target] += ">store:" + step.program() + "@" + frame;
                }
            }
            irisState = step.after();
            return seen;
        }

        private void chimeraStep(PackFlipPlan.Step step, Map<Integer, String> irisReads, Frame what) {
            PackFlipPlan.Step current = sides.advanceTo(step.program(), ops);
            check(step.equals(current), step.program() + " is the step the frame is at");
            for (int target : what.computeStores().getOrDefault(step.program(), Set.of())) {
                if (!allocated(target)) continue;
                PostTargetSides.Image image = sides.readGraph(target, true, ops);
                chimera.put(image, chimera.get(image) + computed(step, target));
            }
            for (Map.Entry<Integer, String> read : irisReads.entrySet()) {
                String token = chimera.get(sides.read(read.getKey()));
                check(read.getValue().equals(token), step.program() + " reads colortex" + read.getKey()
                        + ": iris " + read.getValue() + ", chimera " + token);
            }
            for (int target : what.mips().getOrDefault(step.program(), Set.of())) {
                mip(target, irisReads.get(target), step.program());
            }
            List<PostTargetSides.Image> stored = new ArrayList<>();
            for (int target : what.stores().getOrDefault(step.program(), Set.of())) {
                stored.add(sides.readGraph(target, true, ops));
            }
            for (int target : step.drawBuffers()) {
                if (!allocated(target)) continue;
                PostTargetSides.Image image = sides.write(step, target, ops);
                chimera.put(image, drawn(step, target, chimera.get(image)));
            }
            for (PostTargetSides.Image image : stored) {
                chimera.put(image, chimera.get(image) + ">store:" + step.program() + "@" + frame);
            }
            sides.finish(step);
        }

        private String computed(PackFlipPlan.Step step, int target) {
            return ">compute" + target + ":" + step.program() + "@" + frame;
        }

        /** Builds {@code target}'s mip chain as PackPostTargets does; a kept chain must match the image. */
        private void mip(int target, String expected, String program) {
            PostTargetSides.Image image = sides.readGraph(target, false, ops);
            String token = chimera.get(image);
            check(token != null && token.equals(expected), program + " mips colortex" + target + ": iris "
                    + expected + ", chimera " + token);
            if (sides.mipsCurrent(image)) {
                check(token != null && token.equals(mipSources.get(image)), program + " keeps colortex" + target
                        + "'s mips, built from " + mipSources.get(image) + ", over " + token);
                mipsKept++;
            } else {
                sides.mipsBuilt(image);
                mipSources.put(image, token);
                mipBuilds++;
            }
        }

        /** The world after {@code window}'s group draws into its targets on the side its state names. */
        private void world(PackFrameSchedulePlan.PostWindow window, Set<Integer> targets) {
            check(irisState == sides.state(), "world after " + window + " state");
            // as PackPostTargets.beginGeometry does
            sides.mipsStale();
            for (int target = 1; target < 16; target++) {
                if (!allocated(target)) continue;
                String token = chimera.get(new PostTargetSides.Image(target, sides.readSide(target)));
                check(iris[side(irisState, target)][target].equals(token), "world after " + window
                        + " reads colortex" + target);
            }
            for (int target : targets) {
                if (!allocated(target)) continue;
                String draw = ">world-" + window + "@" + frame;
                iris[side(irisState, target)][target] += draw;
                PostTargetSides.Image image = target == 0 ? new PostTargetSides.Image(0, PostTargetSides.HDR)
                        : new PostTargetSides.Image(target, sides.readSide(target));
                if (target == 0) {
                    check(iris[side(irisState, 0)][0].equals(chimera.get(image) + draw),
                            "the HDR image holds colortex0's world side after " + window);
                }
                chimera.put(image, chimera.get(image) + draw);
            }
        }

        /**
         * A screen change between frames, leaving the HDR image undefined. Chimera accepts losing what
         * the old image alone held, so the Iris model's side falls back to its graph image.
         */
        void replaceHdr() {
            PostTargetSides.Image hdr = new PostTargetSides.Image(0, PostTargetSides.HDR);
            String held = chimera.get(hdr);
            for (int side = 0; side < 2; side++) {
                String graph = chimera.get(new PostTargetSides.Image(0, side));
                if (held != null && held.equals(iris[side][0]) && !held.equals(graph)) iris[side][0] = graph;
            }
            chimera.put(hdr, "undefined");
            sides.hdrReplaced();
        }

        boolean anyImageHolds(String token) {
            return chimera.values().stream().anyMatch(value -> value != null && value.contains(token));
        }

        private void check(boolean condition, String message) {
            if (!condition) mismatches.add("frame " + frame + ": " + message);
        }
    }

    /**
     * Glimmer's prepare2 flips colortex0 without writing it, so the world draws on alt over the clear
     * and the horizon; last frame's image there would sum the horizon to a glow.
     */
    @Test
    void anUnwrittenColortex0InPrepareHandsTheWorldItsClearedSide(@TempDir Path root) throws Exception {
        Harness harness = harness(root, Map.of(
                "prepare2", "/* RENDERTARGETS: 0 */\nvoid main() { discard; }\n",
                "deferred", "uniform sampler2D colortex0;\n/* RENDERTARGETS: 0 */\n" + copies("colortex0")), "");
        for (int frame = 0; frame < 3; frame++) harness.run(Frame.plain(Set.of(0)));
        assertTrue(harness.mismatches.isEmpty(), String.join("\n", harness.mismatches));
        assertEquals("clear0>horizon@2>prepare2@2>world-PREPARE@2", harness.reads.get("deferred").get(0),
                "the world must draw over the cleared side prepare2 left, not an older frame");
    }

    /**
     * Glimmer with colortex0Clear=false: the horizon goes onto the alt side prepare2's flip hands the
     * world, covering last frame's; drawn on main it would sum frame on frame to a glow.
     */
    @Test
    void theHorizonLandsOnTheSideAPrepareFlipHandsACarriedWorld(@TempDir Path root) throws Exception {
        Harness harness = harness(root, Map.of(
                "prepare2", "/* RENDERTARGETS: 0 */\nvoid main() { discard; }\n",
                "deferred", "const bool colortex0Clear = false;\nuniform sampler2D colortex0;\n"
                        + "/* RENDERTARGETS: 0 */\n" + copies("colortex0")), "");
        for (int frame = 0; frame < 3; frame++) harness.run(Frame.plain(Set.of(0)));
        assertTrue(harness.mismatches.isEmpty(), String.join("\n", harness.mismatches));
        assertTrue(harness.reads.get("deferred").get(0).endsWith(">horizon@2>prepare2@2>world-PREPARE@2"),
                "this frame's horizon must lie under prepare2 and the world: " + harness.reads.get("deferred").get(0));
    }

    /**
     * Every way a carried colortex0 can end a frame when a prepare flip puts the world on alt, then a
     * screen change; each next frame must open as Iris's does.
     */
    @Test
    void aCarriedColortex0OpensOnAltWhereverTheLastFrameEnded(@TempDir Path root) throws Exception {
        String prepare = "/* RENDERTARGETS: 0 */\nvoid main() { discard; }\n";
        String keeps = "const bool colortex0Clear = false;\nuniform sampler2D colortex0;\n";
        List<Map<String, String>> packs = List.of(
                Map.of("prepare2", prepare, "deferred1", keeps + "/* RENDERTARGETS: 3 */\n" + copies("colortex0")),
                Map.of("prepare2", prepare, "deferred", keeps + "/* RENDERTARGETS: 0 */\n" + copies("colortex0")),
                Map.of("prepare2", prepare, "deferred", keeps + "/* RENDERTARGETS: 0 */\n" + copies("colortex0"),
                        "composite", keeps + "/* RENDERTARGETS: 0 */\n" + copies("colortex0")));
        for (int index = 0; index < packs.size(); index++) {
            Harness harness = harness(root.resolve("pack" + index), packs.get(index), "");
            for (int frame = 0; frame < 3; frame++) harness.run(Frame.plain(Set.of(0)));
            harness.replaceHdr();
            for (int frame = 3; frame < 5; frame++) harness.run(Frame.plain(Set.of(0)));
            assertTrue(harness.mismatches.isEmpty(), "pack " + index + "\n" + String.join("\n", harness.mismatches));
            assertTrue(!harness.anyImageHolds("undefined"), "pack " + index + ": a new HDR image's content leaked");
        }
    }

    /**
     * A begin pre-flip of colortex0 that prepare's pre-flip undoes: the shadow pass reads alt, but
     * the horizon and the opaque world draw on main, where Iris's gbuffers write.
     */
    @Test
    void theHorizonFollowsTheOpaqueWorldPastABeginFlip(@TempDir Path root) throws Exception {
        Harness harness = harness(root, Map.of(
                "deferred1", "uniform sampler2D colortex0;\n/* RENDERTARGETS: 3 */\n" + copies("colortex0")),
                "flip.begin_pre.colortex0=true\nflip.prepare_pre.colortex0=true\n");
        assertTrue(PackPostChain.windowDue(false, harness.plan, PackFrameSchedulePlan.PostWindow.BEGIN));
        for (int frame = 0; frame < 3; frame++) harness.run(Frame.plain(Set.of(0)));
        assertTrue(harness.mismatches.isEmpty(), String.join("\n", harness.mismatches));
        assertEquals("clear0>horizon@2>world-PREPARE@2", harness.reads.get("deferred1").get(0));
    }

    /**
     * Bloop's composite flips colortex13 but writes it only with Distant Horizons, so the copy-back
     * keeps the water's refraction from outliving its frame.
     */
    @Test
    void anUnwrittenDrawBufferHandsBackWhatTheFrameStartedWith(@TempDir Path root) throws Exception {
        Harness harness = harness(root, Map.of(
                "composite", "const bool colortex13Clear = false;\nuniform sampler2D colortex13;\n"
                        + "/* RENDERTARGETS: 0,13 */\n"
                        + "void main() { gl_FragData[0] = texture2D(colortex13, vec2(0.5)); }\n",
                "composite1", "uniform sampler2D colortex13;\n/* RENDERTARGETS: 0 */\n" + copies("colortex13")),
                "");
        for (int frame = 0; frame < 4; frame++) harness.run(Frame.plain(Set.of(0, 13)));
        assertTrue(harness.mismatches.isEmpty(), String.join("\n", harness.mismatches));
        assertTrue(harness.reads.get("composite").get(13).contains("world"), "composite reads this frame's water");
        String handedBack = harness.reads.get("composite1").get(13);
        assertTrue(!handedBack.contains("world"), "the unwritten flip must hand back what the frame started with: "
                + handedBack);
    }

    /**
     * Photon's flip.composite1.colortex6 makes deferred3's AO current again after composite's fog uses
     * main, and the copy-back hands it to the next frame's deferred3.
     */
    @Test
    void anExplicitFlipHandsTheNextFrameItsHistory(@TempDir Path root) throws Exception {
        Harness harness = harness(root, Map.of(
                "deferred3", "const bool colortex6Clear = false;\nuniform sampler2D colortex6;\n"
                        + "/* RENDERTARGETS: 0,6 */\n" + writes(2),
                "composite", "/* RENDERTARGETS: 6 */\n" + writes(1),
                "composite1", "uniform sampler2D colortex6;\n/* RENDERTARGETS: 0 */\n" + copies("colortex6")),
                "flip.composite1.colortex6=true\n");
        for (int frame = 0; frame < 4; frame++) harness.run(Frame.plain(Set.of(0)));
        assertTrue(harness.mismatches.isEmpty(), String.join("\n", harness.mismatches));
        assertTrue(harness.reads.get("deferred3").get(6).endsWith(">deferred3@2"),
                "deferred3 must read last frame's AO: " + harness.reads.get("deferred3").get(6));
    }

    /**
     * Shrimple's flip.composite21.colortex0 points composite38's bloom at the scene composite21 read,
     * not last frame's image; flip.deferred_pre.colortex0 does the same for deferred14's AO.
     */
    @Test
    void blendsAfterColortex0FlipsLandOnTheScene(@TempDir Path root) throws Exception {
        Harness harness = harness(root, Map.of(
                "deferred14", "/* RENDERTARGETS: 0 */\n" + writes(1),
                "composite21", "uniform sampler2D colortex0;\n/* RENDERTARGETS: 15 */\n" + copies("colortex0"),
                "composite38", "uniform sampler2D colortex15;\n/* RENDERTARGETS: 0 */\n" + copies("colortex15")),
                "flip.deferred_pre.colortex0=true\nflip.composite21.colortex0=true\n"
                        + "blend.composite38=ONE ONE ONE ZERO\nblend.deferred14=ZERO SRC_ALPHA ONE ZERO\n");
        for (int frame = 0; frame < 3; frame++) harness.run(Frame.plain(Set.of(0)));
        assertTrue(harness.mismatches.isEmpty(), String.join("\n", harness.mismatches));
        assertEquals("clear0>horizon@2>world-PREPARE@2>deferred14@2>world-EARLY@2>composite38@2",
                harness.finalReads.get(0),
                "the AO and the bloom must both land on this frame's scene");
    }

    /**
     * Shrimple keeps opaque and translucent deferred data apart with flip.deferred1.colortex1, and
     * flip.composite_pre.colortex1 hands composite the opaque side; without them the world loses its shadows.
     */
    @Test
    void aFlipOfAWorldOnlyTargetSplitsOpaqueFromTranslucent(@TempDir Path root) throws Exception {
        Harness harness = harness(root, Map.of(
                "deferred1", "/* RENDERTARGETS: 6 */\n" + writes(1),
                "composite1", "uniform sampler2D colortex1;\n/* RENDERTARGETS: 0 */\n" + copies("colortex1")),
                "flip.deferred1.colortex1=true\nflip.composite_pre.colortex1=true\n");
        for (int frame = 0; frame < 3; frame++) harness.run(Frame.plain(Set.of(0, 1)));
        assertTrue(harness.mismatches.isEmpty(), String.join("\n", harness.mismatches));
        assertEquals("clear1>world-PREPARE@2", harness.reads.get("composite1").get(1),
                "composite must read the opaque data alone");
    }

    /** A step Chimera cannot run passes its input through, so later passes still read the sides Iris's read. */
    @Test
    void aSkippedStepPassesItsInputThrough(@TempDir Path root) throws Exception {
        Harness harness = harness(root, Map.of(
                "composite3", "uniform sampler2D colortex0;\n/* RENDERTARGETS: 0,2 */\n" + writes(2),
                "composite4", "uniform sampler2D colortex0;\n/* RENDERTARGETS: 0,2 */\n" + writes(2),
                "composite5", "uniform sampler2D colortex0;\nuniform sampler2D colortex2;\n/* RENDERTARGETS: 0 */\n"
                        + copies("colortex2")), "");
        Frame skipping = new Frame(Set.of("composite4"), Set.of(0), Map.of(), Map.of());
        for (int frame = 0; frame < 3; frame++) harness.run(skipping);
        assertTrue(harness.mismatches.isEmpty(), String.join("\n", harness.mismatches));
        assertTrue(harness.reads.get("composite5").get(0).endsWith(">composite3@2"),
                "composite3's output must survive the skipped composite4: " + harness.reads.get("composite5").get(0));
    }

    /**
     * Stores through colorimg0 and mips of colortex0 need it as a graph image: the HDR image's newer
     * content goes back to the side first, and a store leaves the HDR image behind it.
     */
    @Test
    void storesAndMipsOfColortex0SeeTheWorld(@TempDir Path root) throws Exception {
        Harness harness = harness(root, Map.of(
                "deferred1", "uniform sampler2D colortex0;\n/* RENDERTARGETS: 3 */\n" + copies("colortex0"),
                "deferred2", "uniform sampler2D colortex0;\n/* RENDERTARGETS: 0 */\n" + copies("colortex0"),
                "composite1", "uniform sampler2D colortex0;\n/* RENDERTARGETS: 3 */\n" + copies("colortex0")), "");
        Frame frame = new Frame(Set.of(), Set.of(0),
                Map.of("deferred1", Set.of(0), "composite1", Set.of(0)),
                Map.of("deferred2", Set.of(0), "composite1", Set.of(0)));
        for (int index = 0; index < 3; index++) harness.run(frame);
        assertTrue(harness.mismatches.isEmpty(), String.join("\n", harness.mismatches));
    }

    /** A mip chain is kept while nothing writes its image; the world, a draw or a compute's store rebuilds it. */
    @Test
    void aMipChainIsKeptUntilItsImageChanges(@TempDir Path root) throws Exception {
        String reads = "uniform sampler2D colortex2;\n/* RENDERTARGETS: 0 */\n" + copies("colortex2");
        Harness harness = harness(root, Map.of("deferred1", reads, "composite1", reads, "composite2", reads,
                "composite3", "/* RENDERTARGETS: 2 */\n" + writes(1), "composite4", reads, "composite5", reads), "");
        Set<Integer> colortex2 = Set.of(2);
        Frame frame = new Frame(Set.of(), Set.of(0, 2), Map.of(),
                Map.of("deferred1", colortex2, "composite1", colortex2, "composite2", colortex2,
                        "composite4", colortex2, "composite5", colortex2, "final", colortex2),
                Map.of("composite5", colortex2));
        for (int index = 0; index < 3; index++) harness.run(frame);
        assertTrue(harness.mismatches.isEmpty(), String.join("\n", harness.mismatches));
        assertEquals(4, harness.mipBuilds, "deferred1, composite1 after the world, composite4, composite5");
        assertEquals(2, harness.mipsKept, "composite2 and final");
    }

    /** colortex0Clear=false keeps colortex0 across frames, as in Iris: the world draws over main. */
    @Test
    void anUnclearedColortex0CarriesTheFinalImageIntoTheNextFrame(@TempDir Path root) throws Exception {
        Harness harness = harness(root, Map.of(
                "deferred1", "const bool colortex0Clear = false;\nuniform sampler2D colortex0;\n"
                        + "/* RENDERTARGETS: 0 */\n" + copies("colortex0"),
                "composite1", "uniform sampler2D colortex0;\n/* RENDERTARGETS: 0 */\n" + copies("colortex0")), "");
        for (int frame = 0; frame < 3; frame++) harness.run(Frame.plain(Set.of(0)));
        assertTrue(harness.mismatches.isEmpty(), String.join("\n", harness.mismatches));
        assertTrue(harness.reads.get("deferred1").get(0).contains(">composite1@1>horizon@2>world-PREPARE@2"),
                "the world must draw over last frame's final image: " + harness.reads.get("deferred1").get(0));
        assertTrue(harness.frameStartCopies <= 2, "alt back from the HDR image, main into it: "
                + harness.frameStartCopies);
    }

    /**
     * A screen change makes a new HDR image between frames, so the next frame takes colortex0 from the
     * graph sides instead of writing the new image's undefined content back.
     */
    @Test
    void aNewHdrImageFromAScreenChangeIsNeverWrittenBack(@TempDir Path root) throws Exception {
        Harness harness = harness(root, Map.of(
                "deferred1", "const bool colortex0Clear = false;\nuniform sampler2D colortex0;\n"
                        + "/* RENDERTARGETS: 0 */\n" + copies("colortex0"),
                "composite1", "uniform sampler2D colortex0;\n/* RENDERTARGETS: 0 */\n" + copies("colortex0")), "");
        for (int frame = 0; frame < 2; frame++) harness.run(Frame.plain(Set.of(0)));
        harness.replaceHdr();
        for (int frame = 2; frame < 4; frame++) harness.run(Frame.plain(Set.of(0)));
        assertTrue(harness.mismatches.isEmpty(), String.join("\n", harness.mismatches));
        assertTrue(!harness.anyImageHolds("undefined"), "a new HDR image's content reached a target");
    }

    /** A kept colortex0 no pass writes: the HDR image already holds main, so carrying it over copies nothing. */
    @Test
    void aColortex0NoPassWritesCarriesOverWithoutACopy(@TempDir Path root) throws Exception {
        Harness harness = harness(root, Map.of(
                "deferred1", "const bool colortex0Clear = false;\nuniform sampler2D colortex0;\n"
                        + "/* RENDERTARGETS: 3 */\n" + copies("colortex0")), "");
        for (int frame = 0; frame < 3; frame++) harness.run(Frame.plain(Set.of(0)));
        assertTrue(harness.mismatches.isEmpty(), String.join("\n", harness.mismatches));
        assertEquals(0, harness.frameStartCopies);
        assertTrue(harness.reads.get("deferred1").get(0).startsWith("clear0>horizon@0>world-PREPARE@0>world-EARLY@0"),
                harness.reads.get("deferred1").get(0));
    }

    /**
     * A target sampled but never written, as Kappa's colortex12 by default, reads the clear colour, since
     * Iris clears it on its first frame (clearPassesFull).
     */
    @Test
    void aTargetNoPassWritesReadsItsFirstFrameClear(@TempDir Path root) throws Exception {
        Harness harness = harness(root, Map.of(
                "composite1", "const bool colortex12Clear = false;\nuniform sampler2D colortex0;\n"
                        + "/* RENDERTARGETS: 12 */\n" + copies("colortex0"),
                "composite2", "uniform sampler2D colortex12;\n/* RENDERTARGETS: 0 */\n" + copies("colortex12")),
                "program.composite1.enabled=false\n");
        for (int frame = 0; frame < 2; frame++) harness.run(Frame.plain(Set.of(0)));
        assertTrue(harness.mismatches.isEmpty(), String.join("\n", harness.mismatches));
        assertEquals("clear12", harness.reads.get("composite2").get(12));
    }

    /**
     * A prepare group with no pass but a flip.prepare_pre entry still opens, as Iris builds every group;
     * a pre-flip set back to false opens nothing.
     */
    @Test
    void aGroupWhoseOnlyWorkIsAPreFlipStillOpens(@TempDir Path root) throws Exception {
        Harness harness = harness(root, Map.of(
                "deferred1", "uniform sampler2D colortex0;\nuniform sampler2D colortex3;\n/* RENDERTARGETS: 0 */\n"
                        + copies("colortex3")),
                "flip.prepare_pre.colortex0=true\nflip.prepare_pre.colortex3=true\n"
                        + "flip.begin_pre.colortex5=true\nflip.begin_pre.colortex5=false\n");
        assertTrue(PackPostChain.windowDue(false, harness.plan, PackFrameSchedulePlan.PostWindow.PREPARE));
        assertTrue(!PackPostChain.windowDue(false, harness.plan, PackFrameSchedulePlan.PostWindow.BEGIN),
                "a pre-flip set back to false flips nothing");
        for (int frame = 0; frame < 3; frame++) harness.run(Frame.plain(Set.of(0, 3)));
        assertTrue(harness.mismatches.isEmpty(), String.join("\n", harness.mismatches));
        assertEquals("clear3>world-PREPARE@2", harness.reads.get("deferred1").get(3));
        assertEquals("clear0>horizon@2>world-PREPARE@2", harness.reads.get("deferred1").get(0));
    }

    /** A held draw buffer (flip=false) is written on its other side and stays unread until a later flip. */
    @Test
    void aHeldDrawBufferKeepsItsReadSide(@TempDir Path root) throws Exception {
        Harness harness = harness(root, Map.of(
                "composite1", "uniform sampler2D colortex2;\n/* RENDERTARGETS: 0,2 */\n" + writes(2),
                "composite2", "uniform sampler2D colortex2;\n/* RENDERTARGETS: 0 */\n" + copies("colortex2"),
                "composite3", "uniform sampler2D colortex2;\n/* RENDERTARGETS: 0 */\n" + copies("colortex2")),
                "flip.composite1.colortex2=false\nflip.composite2.colortex2=true\n");
        for (int frame = 0; frame < 2; frame++) harness.run(Frame.plain(Set.of(0)));
        assertTrue(harness.mismatches.isEmpty(), String.join("\n", harness.mismatches));
        assertEquals("clear2", harness.reads.get("composite2").get(2), "the held write must not be read yet");
        assertEquals("clear2>composite1@1", harness.reads.get("composite3").get(2), "the flip exposes it");
    }

    /** A history target its pass rewrites in full, as TAA's, swaps sides and reads as Iris's copy. */
    @Test
    void aRewrittenAltSwapsInsteadOfCopying(@TempDir Path root) throws Exception {
        Harness harness = history(root, "").swapping();
        for (int frame = 0; frame < 4; frame++) harness.run(Frame.plain(Set.of(0)));
        assertTrue(harness.mismatches.isEmpty(), String.join("\n", harness.mismatches));
        assertTrue(harness.swaps(7));
        assertEquals(0, harness.frameStartCopies);
        assertEquals(">composite@2", harness.reads.get("composite").get(7), "composite reads last frame's history");
    }

    /** A blend, a discard or a pre-flip leaves alt's content in view, so each keeps the copy. */
    @Test
    void aPartialWriteOrAPreFlipKeepsTheCopy(@TempDir Path root) throws Exception {
        List<Harness> kept = List.of(
                history(root.resolve("blend"), "blend.composite=ONE ONE ONE ONE\n").swapping(),
                history(root.resolve("pre"), "flip.composite_pre.colortex7=true\n").swapping(),
                harness(root.resolve("discard"), Map.of("composite", "const bool colortex7Clear = false;\n"
                        + "uniform sampler2D colortex7;\n/* RENDERTARGETS: 7 */\nvarying vec2 texcoord;\n"
                        + "void main() {\n    if (texcoord.x < 0.5) discard;\n"
                        + "    gl_FragColor = texture2D(colortex7, texcoord);\n}\n"), "").swapping());
        for (Harness harness : kept) {
            for (int frame = 0; frame < 4; frame++) harness.run(Frame.plain(Set.of(0)));
            assertTrue(harness.mismatches.isEmpty(), String.join("\n", harness.mismatches));
            assertTrue(!harness.swaps(7), "the copy must stay");
        }
    }

    /** An explicit flip before any pass rewrites alt shows alt itself, so the copy stays. */
    @Test
    void anExplicitFlipBeforeAnyRewriteKeepsTheCopy(@TempDir Path root) throws Exception {
        Harness harness = harness(root, Map.of(
                "composite", "const bool colortex7Clear = false;\nuniform sampler2D colortex0;\n"
                        + "/* RENDERTARGETS: 0 */\n" + copies("colortex0"),
                "composite1", "uniform sampler2D colortex7;\n/* RENDERTARGETS: 0 */\n" + copies("colortex7")),
                "flip.composite.colortex7=true\n").swapping();
        for (int frame = 0; frame < 4; frame++) harness.run(Frame.plain(Set.of(0, 7)));
        assertTrue(harness.mismatches.isEmpty(), String.join("\n", harness.mismatches));
        assertTrue(!harness.swaps(7));
    }

    /** Bloop's unwritten colortex13 hands back what the frame started with, which a swap would not. */
    @Test
    void anUnwrittenDrawBufferKeepsTheCopy(@TempDir Path root) throws Exception {
        Harness harness = harness(root, Map.of(
                "composite", "const bool colortex13Clear = false;\nuniform sampler2D colortex13;\n"
                        + "/* RENDERTARGETS: 0,13 */\n"
                        + "void main() { gl_FragData[0] = texture2D(colortex13, vec2(0.5)); }\n",
                "composite1", "uniform sampler2D colortex13;\n/* RENDERTARGETS: 0 */\n" + copies("colortex13")),
                "").swapping();
        for (int frame = 0; frame < 4; frame++) harness.run(Frame.plain(Set.of(0, 13)));
        assertTrue(harness.mismatches.isEmpty(), String.join("\n", harness.mismatches));
        assertTrue(!harness.swaps(13));
    }

    /** The harness sees a swap the plan cannot prove: one over a blended pass shows as a mismatch. */
    @Test
    void anUnprovenSwapShowsAsAMismatch(@TempDir Path root) throws Exception {
        Harness harness = history(root, "blend.composite=ONE ONE ONE ONE\n")
                .swapping(step -> -1);
        for (int frame = 0; frame < 4; frame++) harness.run(Frame.plain(Set.of(0)));
        assertTrue(harness.swaps(7));
        assertTrue(!harness.mismatches.isEmpty(), "a swap over a blend must not read as Iris's copy");
    }

    /** A pass loads no draw buffer it overwrites in full; a blend, or writes not yet confirmed, keep the load. */
    @Test
    void aFullyOverwrittenDrawBufferIsNotLoaded(@TempDir Path root) throws Exception {
        assertTrue(history(root.resolve("full"), "").swapping().overwrites("composite", 7));
        assertTrue(!history(root.resolve("blend"), "blend.composite=ONE ONE ONE ONE\n").swapping()
                .overwrites("composite", 7));
        assertTrue(!history(root.resolve("unconfirmed"), "").overwrites("composite", 7));
    }

    /** composite reads colortex7, its own history, and writes the other side, as a TAA pass does. */
    private static Harness history(Path root, String properties) throws Exception {
        return harness(root, Map.of("composite", "const bool colortex7Clear = false;\nuniform sampler2D colortex7;\n"
                + "/* RENDERTARGETS: 7 */\n" + copies("colortex7")), properties);
    }

    /**
     * One corpus pack over several frames, also with steps skipped and with stores and mips everywhere
     * so the HDR image's write-backs run; returns the pack's planned steps.
     */
    static int checkCorpusPack(Path pack, PackProbe.Analysis analysis, List<String> failures) {
        PackTargetGraphPlan graph = PackTargetGraphPlan.build(analysis.plan().activePrograms(), analysis.config(),
                analysis.plan().resources(), 1920, 1080, 8, 16384);
        Set<Integer> world = worldTargets(analysis.plan().activePrograms());
        List<PackFlipPlan.Step> planned = graph.flips().steps();
        Set<String> skipped = new TreeSet<>();
        Map<String, Set<Integer>> stores = new HashMap<>();
        Map<String, Set<Integer>> mips = new HashMap<>();
        for (int index = 0; index < planned.size(); index++) {
            PackFlipPlan.Step step = planned.get(index);
            if (index % 3 == 2) skipped.add(step.program());
            stores.put(step.program(), Set.of(0));
            Set<Integer> mipped = new TreeSet<>(step.drawBuffers());
            mipped.add(0);
            mips.put(step.program(), mipped);
        }
        List<Frame> variants = List.of(Frame.plain(world), new Frame(skipped, world, Map.of(), Map.of()),
                new Frame(Set.of(), world, stores, mips));
        int swapped = 0;
        for (boolean swapping : List.of(false, true)) {
            for (Frame variant : variants) {
                Harness harness = swapping ? Harness.of(graph).swapping() : Harness.of(graph);
                for (int frame = 0; frame < 3; frame++) harness.run(variant);
                swapped = Math.max(swapped, harness.swaps);
                harness.mismatches.stream().limit(5).forEach(failure -> failures.add(pack.getFileName() + " "
                        + (variant.skipped().isEmpty() ? variant.stores().isEmpty() ? "plain" : "stores" : "skips")
                        + (swapping ? " swapping" : "") + ": " + failure));
            }
        }
        Harness own = Harness.of(graph).swapping();
        Frame frame = packFrame(graph, analysis, world);
        for (int index = 0; index < 3; index++) own.run(frame);
        own.mismatches.stream().limit(5).forEach(failure -> failures.add(pack.getFileName() + " own: " + failure));
        int covered = planned.stream().mapToInt(step -> Integer.bitCount(step.covers())).sum();
        int buffers = planned.stream().mapToInt(step -> step.drawBuffers().size()).sum();
        System.out.printf("[chimera] flip sides %s: %d steps, %d swaps, mip chains %d built, %d kept,"
                        + " draw buffers %d of %d covered%n", pack.getFileName(), planned.size(), swapped,
                own.mipBuilds, own.mipsKept, covered, buffers);
        return planned.size();
    }

    /** The pack's own mip chains and colorimgN stores; a pass with only computes stores before the next step. */
    private static Frame packFrame(PackTargetGraphPlan graph, PackProbe.Analysis analysis, Set<Integer> world) {
        Map<String, Set<Integer>> mips = new HashMap<>();
        Map<String, Set<Integer>> stores = new HashMap<>();
        Set<String> skipped = new TreeSet<>();
        List<String> steps = new ArrayList<>();
        for (TargetStep step : graph.steps()) {
            String name = step.programName();
            if (!step.executable()) {
                skipped.add(name);
                continue;
            }
            mips.put(name, new TreeSet<>(step.mipmapTargets()));
            if (step.finalStage()) continue;
            steps.add(name);
            Set<Integer> stored = new TreeSet<>();
            for (var image : analysis.plan().advancedResources().bindingLayout(name).storageImages()) {
                if (image.target() >= 0) stored.add(image.target());
            }
            stores.put(name, stored);
        }
        Comparator<String> order = PostTargetPlan.programComparator();
        steps.sort(order);
        Map<String, Set<Integer>> computes = new HashMap<>();
        for (PassComputePlan.PassCompute compute : analysis.passComputes().computes()) {
            if (!compute.supported() || PassComputePlan.isSetup(compute.pass())
                    || PassComputePlan.isShadowcomp(compute.pass())) {
                continue;
            }
            String before = steps.stream().filter(name -> order.compare(name, compute.pass()) >= 0)
                    .findFirst().orElse("final");
            for (PassComputePlan.Binding binding : compute.bindings()) {
                if (binding.kind() == PassComputePlan.Kind.TARGET_IMAGE) {
                    computes.computeIfAbsent(before, ignored -> new TreeSet<>()).add(binding.target());
                }
            }
        }
        return new Frame(skipped, world, stores, mips, computes);
    }

    /** colortex0 and every target a world program writes. */
    private static Set<Integer> worldTargets(List<PackProgramPlan> programs) {
        Set<Integer> targets = new TreeSet<>(Set.of(0));
        for (PackProgramPlan program : programs) {
            if (program.geometryOutputPlan() != null && program.executable()) {
                targets.addAll(program.geometryOutputPlan().targetSlots());
            }
        }
        targets.removeIf(target -> target < 0 || target > 15);
        return targets;
    }

    private static String writes(int outputs) {
        StringBuilder body = new StringBuilder("void main() {\n");
        for (int index = 0; index < outputs; index++) {
            body.append("    gl_FragData[").append(index).append("] = vec4(").append(index).append(".0);\n");
        }
        return body.append("}\n").toString();
    }

    private static String copies(String sampler) {
        return "varying vec2 texcoord;\nvoid main() {\n    gl_FragColor = texture2D(" + sampler + ", texcoord);\n}\n";
    }

    private static Harness harness(Path root, Map<String, String> programs, String properties) throws Exception {
        Path shaders = Files.createDirectories(root.resolve("shaders"));
        for (Map.Entry<String, String> program : programs.entrySet()) {
            Files.writeString(shaders.resolve(program.getKey() + ".fsh"), "#version 120\n" + program.getValue());
        }
        Files.writeString(shaders.resolve("final.fsh"), "#version 120\nuniform sampler2D colortex0;\n"
                + "varying vec2 texcoord;\n\nvoid main() {\n    gl_FragColor = texture2D(colortex0, texcoord);\n}\n");
        Files.writeString(shaders.resolve("shaders.properties"), properties);
        PackProbe.Analysis analysis = PackProbe.analyze(root);
        PackTargetGraphPlan graph = PackTargetGraphPlan.build(analysis.plan().activePrograms(), analysis.config(),
                analysis.plan().resources(), 16, 16, 8, 16384);
        assertTrue(graph.steps().stream().allMatch(step -> step.executable()),
                "every fixture pass must plan: " + graph.deviations());
        return Harness.of(graph);
    }
}
