// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.IntPredicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Where DLSS runs in a pack's post chain: right after its family's TAA pass, whose first output {@code colour} DLSS
 * upscales, so the passes after it, the tail, run at window size. The tail starts from the targets in
 * {@code seeds} and the depth in {@code depthSeeds} as the split left them, upscaled, and hands {@code carried}
 * back down for the next frame's passes before it. A plan with a refusal leaves DLSS after final.
 */
public record DlssSplitPlan(String stage, int colour, List<String> tail, Set<Integer> seeds, Set<String> depthSeeds,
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
    /** One to three components with alpha among them; a read of all four needn't use it. */
    private static final Pattern ALPHA_PICK = Pattern.compile("\\s*\\.\\s*(?=\\w*[awq])[rgbaxyzwstpq]{1,3}\\b");

    public DlssSplitPlan {
        tail = List.copyOf(tail);
        seeds = Collections.unmodifiableSet(new TreeSet<>(seeds));
        depthSeeds = Collections.unmodifiableSet(new TreeSet<>(depthSeeds));
        carried = Collections.unmodifiableSet(new TreeSet<>(carried));
    }

    public static DlssSplitPlan refused(String why) {
        return new DlssSplitPlan(null, -1, List.of(), Set.of(), Set.of(), Set.of(), why);
    }

    public boolean splits() {
        return refusal == null;
    }

    /** The split for {@code family}'s pack, whose programs {@code graph} orders; {@code computes} names passes. */
    public static DlssSplitPlan of(String family, List<PackProgramPlan> programs, PackTargetGraphPlan graph,
                                   PackResourcePlan resources, Set<String> computes) {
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
        TargetStep taa = steps.get(split);
        String why = stageRefusal(taa, split == steps.size() - 1, computes);
        if (why != null) return refused(why);
        List<TargetStep> head = steps.subList(0, split + 1);
        List<TargetStep> tail = steps.subList(split + 1, steps.size());
        Set<Integer> worldWrites = new TreeSet<>();
        programs.forEach(program -> {
            if (program.geometryOutputPlan() != null) worldWrites.addAll(program.geometryOutputPlan().targetSlots());
        });
        Set<Integer> seeds = seeds(head, tail, worldWrites);
        int colour = taa.outputTargets().getFirst();
        if (!seeds.contains(colour)) return refused("the tail doesn't read colortex" + colour);
        Set<String> depthSeeds = new TreeSet<>();
        why = tailRefusal(tail, byName, seeds, resources, depthSeeds);
        if (why != null) return refused(why);
        Set<Integer> carried = carried(graph.geometryReads(), target -> graph.target(target) != null
                && !graph.target(target).clear(), head, tail, worldWrites);
        // colortex0 comes back through the world's image, which no copy reaches
        if (carried.contains(0)) return refused("the passes before it read colortex0 from the tail");
        return new DlssSplitPlan(taa.programName(), colour, tail.stream().map(TargetStep::programName).toList(),
                seeds, depthSeeds, carried, null);
    }

    /** Why DLSS can't run right after {@code taa}, or null. */
    private static String stageRefusal(TargetStep taa, boolean last, Set<String> computes) {
        String name = taa.programName();
        if (taa.finalStage() || last) return "nothing runs after its TAA";
        // the tail runs in the window after the translucents, which holds the composites
        if (!name.startsWith("composite")) return name + " is no composite";
        if (taa.outputTargets().isEmpty()) return name + " writes nothing";
        // the tail's targets have no computes to run them
        if (computes.stream().anyMatch(pass -> PostTargetPlan.programComparator().compare(pass, name) > 0)) {
            return "a compute runs after " + name;
        }
        return null;
    }

    /** Why the tail can't run at window size, or null; fills {@code depthSeeds} with the depth it reads. */
    private static String tailRefusal(List<TargetStep> tail, Map<String, PackProgramPlan> byName, Set<Integer> seeds,
                                      PackResourcePlan resources, Set<String> depthSeeds) {
        for (TargetStep step : tail) {
            for (PackResourceBinding binding : resources.bindings(step.programName())) {
                String name = step.programName();
                if (binding.kind() == PackResourceKind.ADVANCED_IMAGE) return name + " reads a custom image";
                // the window has no copy of it, and it is read at the size the world is drawn at
                if (binding.kind() == PackResourceKind.LOD_DEPTH) return name + " reads the LODs' depth";
                if (binding.kind() == PackResourceKind.DEPTH) depthSeeds.add(binding.resourceKey());
            }
            String fixed = fixedFetch(byName.get(step.programName()), seeds, resources);
            if (fixed != null) return step.programName() + " reads " + fixed + " at a fixed texel";
        }
        return null;
    }

    /** What the tail reads that the head or the world wrote this frame; what only it writes is its own last frame's. */
    static Set<Integer> seeds(List<TargetStep> head, List<TargetStep> tail, Set<Integer> worldWrites) {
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
    static Set<Integer> carried(Set<Integer> worldReads, IntPredicate kept, List<TargetStep> head,
                                List<TargetStep> tail, Set<Integer> worldWrites) {
        Set<Integer> headRead = new TreeSet<>(worldReads);
        Set<Integer> headWritten = new TreeSet<>();
        for (TargetStep step : head) {
            headWritten.addAll(worldWrites(step, worldWrites));
            step.readTargets().stream().filter(read -> !headWritten.contains(read)).forEach(headRead::add);
            headWritten.addAll(step.outputTargets());
        }
        Set<Integer> carried = new TreeSet<>();
        for (int target : written(tail)) {
            if (headRead.contains(target) && kept.test(target)) carried.add(target);
        }
        return carried;
    }

    /**
     * Why {@code upscaler} can't take the colour at the split, or null: without {@code reads} it has
     * no name for the target's format, and without {@code keepsAlpha} it drops one that a pass after it reads.
     */
    public String colourRefusal(String upscaler, boolean reads, boolean keepsAlpha, List<PackProgramPlan> programs,
                                PackResourcePlan resources) {
        if (!reads) return upscaler + " can't read colortex" + colour;
        String reader = keepsAlpha ? null : alphaReader(programs, resources);
        return reader == null ? null : reader + " reads colortex" + colour + "'s alpha, which " + upscaler + " drops";
    }

    /** The first pass of the tail that picks the alpha out of the upscaled colour, or null. */
    public String alphaReader(List<PackProgramPlan> programs, PackResourcePlan resources) {
        for (PackProgramPlan program : programs) {
            String source = tail.contains(program.name()) ? program.program().executableFragmentSource() : null;
            if (source == null) continue;
            for (PackResourceBinding binding : resources.bindings(program.name())) {
                Integer target = PackResourcePlan.targetIndex(binding.resourceKey());
                if (target != null && target == colour && picksAlpha(source, binding.sampler())) return program.name();
            }
        }
        return null;
    }

    /** Whether {@code source} picks the alpha of a call on {@code sampler}, there or from a variable it fills whole. */
    static boolean picksAlpha(String source, String sampler) {
        Matcher call = Pattern.compile("(?:(\\w+)\\s*=\\s*)?\\b\\w+\\s*(\\()\\s*" + sampler + "\\b").matcher(source);
        while (call.find()) {
            String rest = source.substring(callEnd(source, call.start(2))).stripLeading();
            if (ALPHA_PICK.matcher(rest).lookingAt()) return true;
            if (call.group(1) != null && !rest.startsWith(".")
                    && Pattern.compile("\\b" + call.group(1) + ALPHA_PICK).matcher(source).find()) {
                return true;
            }
        }
        return false;
    }

    /** Past the bracket that closes the one at {@code start}. */
    private static int callEnd(String source, int start) {
        int open = 0;
        for (int at = start; at < source.length(); at++) {
            char next = source.charAt(at);
            if (next == '(') open++;
            if (next == ')' && --open == 0) return at + 1;
        }
        return source.length();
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
