// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Where DLSS runs in a pack's post chain: right after its family's TAA pass, so the passes after it, the tail, run at
 * window size. The tail starts from the targets in {@code seeds} and the depth in {@code depthSeeds} as the split
 * left them, upscaled, and hands {@code carried} back down for the next frame's passes before it. A plan with a
 * refusal leaves DLSS after final.
 */
public record DlssSplitPlan(String stage, List<String> tail, Set<Integer> seeds, Set<String> depthSeeds,
                            Set<Integer> carried, String refusal) {
    /** Text only each family's TAA program holds: a definition its DLSS patches leave in place. */
    private static final Map<String, String> MARKERS = Map.ofEntries(
            Map.entry("Complementary", "void DoTAA("),
            Map.entry("Complementary r4", "void DoTAA("),
            Map.entry("BSL", "vec4 TemporalAA("),
            Map.entry("Kappa", "vec4 TextureLanczosTonemapped("),
            Map.entry("Vanilla Plus", "vec3 applyTAA("),
            Map.entry("Bliss", "vec4 computeTAA("),
            Map.entry("MakeUp", "vec3 fastTaa("),
            Map.entry("E-LITE", "vec3 fast_taa("),
            Map.entry("AstraLex", "void TAA(inout vec3 color"),
            Map.entry("Super Duper Vanilla", "vec3 textureTAA("),
            Map.entry("I Like Vanilla", "void doTemporalFilter("),
            Map.entry("Mellow", "vec3 TAA(inout vec3 Color"),
            Map.entry("Shrimple", "ApplyTAA(const in"),
            Map.entry("Solas", "vec4 TemporalAA("),
            Map.entry("Insanity", "vec4 TemporalAA("),
            Map.entry("DrDestens", "float historyWeight"));
    private static final Pattern FIXED_FETCH = Pattern.compile(
            "texelFetch\\s*\\(\\s*(\\w+)\\s*,\\s*ivec2\\s*\\(\\s*-?\\d+\\s*(?:,\\s*-?\\d+\\s*)?\\)");

    public DlssSplitPlan {
        tail = List.copyOf(tail);
        seeds = Collections.unmodifiableSet(new TreeSet<>(seeds));
        depthSeeds = Collections.unmodifiableSet(new TreeSet<>(depthSeeds));
        carried = Collections.unmodifiableSet(new TreeSet<>(carried));
    }

    public static DlssSplitPlan refused(String why) {
        return new DlssSplitPlan(null, List.of(), Set.of(), Set.of(), Set.of(), why);
    }

    public boolean splits() {
        return refusal == null;
    }

    /** The split for {@code family}'s pack, whose programs {@code graph} orders. */
    public static DlssSplitPlan of(String family, List<PackProgramPlan> programs, PackTargetGraphPlan graph,
                                   PackResourcePlan resources) {
        String marker = MARKERS.get(family);
        if (marker == null) return refused("no known TAA pass");
        Map<String, PackProgramPlan> byName = new HashMap<>();
        programs.forEach(program -> byName.put(program.name(), program));
        List<TargetStep> steps = graph.steps();
        List<Integer> holding = new ArrayList<>();
        for (int i = 0; i < steps.size(); i++) {
            PackProgramPlan program = byName.get(steps.get(i).programName());
            String source = program == null ? null : program.program().executableFragmentSource();
            if (source != null && source.contains(marker)) holding.add(i);
        }
        if (holding.size() != 1) return refused(holding.size() + " passes hold " + marker);
        int split = holding.getFirst();
        if (steps.get(split).finalStage() || split == steps.size() - 1) return refused("nothing runs after its TAA");
        List<TargetStep> head = steps.subList(0, split + 1);
        List<TargetStep> tail = steps.subList(split + 1, steps.size());
        Set<Integer> worldWrites = new TreeSet<>();
        programs.forEach(program -> {
            if (program.geometryOutputPlan() != null) worldWrites.addAll(program.geometryOutputPlan().targetSlots());
        });
        Set<Integer> seeds = seeds(head, tail, worldWrites);
        Set<String> depthSeeds = new TreeSet<>();
        for (TargetStep step : tail) {
            for (PackResourceBinding binding : resources.bindings(step.programName())) {
                if (binding.kind() == PackResourceKind.ADVANCED_IMAGE) {
                    return refused(step.programName() + " reads a custom image");
                }
                if (binding.kind() == PackResourceKind.DEPTH) depthSeeds.add(binding.resourceKey());
            }
            String fixed = fixedFetch(byName.get(step.programName()), seeds, resources);
            if (fixed != null) return refused(step.programName() + " reads " + fixed + " at a fixed texel");
        }
        return new DlssSplitPlan(steps.get(split).programName(), tail.stream().map(TargetStep::programName).toList(),
                seeds, depthSeeds, carried(graph, head, tail, worldWrites), null);
    }

    /** What the tail reads that the head or the world wrote this frame; what only it writes is its own last frame's. */
    private static Set<Integer> seeds(List<TargetStep> head, List<TargetStep> tail, Set<Integer> worldWrites) {
        Set<Integer> headWrites = new TreeSet<>(worldWrites);
        head.forEach(step -> headWrites.addAll(step.outputTargets()));
        Set<Integer> tailWrites = written(tail);
        Set<Integer> seeds = new TreeSet<>();
        Set<Integer> written = new TreeSet<>();
        for (TargetStep step : tail) {
            for (int read : step.readTargets()) {
                if (!written.contains(read) && (headWrites.contains(read) || !tailWrites.contains(read))) {
                    seeds.add(read);
                }
            }
            written.addAll(step.outputTargets());
        }
        return seeds;
    }

    /** What the tail writes that the world or a pass before the split reads from last frame, kept each frame. */
    private static Set<Integer> carried(PackTargetGraphPlan graph, List<TargetStep> head, List<TargetStep> tail,
                                        Set<Integer> worldWrites) {
        Set<Integer> headRead = new TreeSet<>(graph.geometryReads());
        Set<Integer> headWritten = new TreeSet<>();
        for (TargetStep step : head) {
            headWritten.addAll(worldWrites(step, worldWrites));
            step.readTargets().stream().filter(read -> !headWritten.contains(read)).forEach(headRead::add);
            headWritten.addAll(step.outputTargets());
        }
        Set<Integer> carried = new TreeSet<>();
        for (int target : written(tail)) {
            TargetSpec spec = graph.target(target);
            if (headRead.contains(target) && spec != null && !spec.clear()) carried.add(target);
        }
        return carried;
    }

    private static Set<Integer> written(List<TargetStep> steps) {
        Set<Integer> written = new TreeSet<>();
        steps.forEach(step -> written.addAll(step.outputTargets()));
        return written;
    }

    /** The world draws after begin and prepare, so a deferred or composite pass sees its targets. */
    private static Set<Integer> worldWrites(TargetStep step, Set<Integer> worldWrites) {
        String name = step.programName();
        return name.startsWith("begin") || name.startsWith("prepare") ? Set.of() : worldWrites;
    }

    /** The first seeded target {@code program} fetches at a literal texel, such as a value stored in one pixel. */
    private static String fixedFetch(PackProgramPlan program, Set<Integer> seeds, PackResourcePlan resources) {
        if (program == null) return null;
        String source = program.program().executableFragmentSource();
        if (source == null) return null;
        Matcher matcher = FIXED_FETCH.matcher(source);
        while (matcher.find()) {
            String resource = resources.frameResource(program.name(), matcher.group(1));
            Integer target = resource == null ? null : PackResourcePlan.targetIndex(resource);
            if (target != null && seeds.contains(target)) return "colortex" + target;
        }
        return null;
    }
}
