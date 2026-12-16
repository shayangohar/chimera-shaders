// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Who observes the pack's shadow pass, and so whether it runs. Iris builds its ShadowRenderer only when
 * {@code shadow.enabled} is true or a program outside the shadow pass samples a shadow target, and turns vanilla
 * entity shadows off with it.
 *
 * Iris skips a shadow pass whose programs only write pack images; Chimera runs it.
 *
 * @param readers the programs and pass computes outside the shadow pass that read a shadow target
 * @param writers the shadow-pass programs and shadowcomp computes that write beyond the shadow targets
 * @param drawsTranslucent whether the translucent layer is drawn: the pack allows it and something sees it
 * @param copiesOpaqueDepth whether shadowtex1 needs its own image: something reads it, and the pass draws more after
 *     it or reads it itself
 */
public record ShadowPassUse(Enabled enabled, List<String> readers, List<String> writers, boolean drawsTranslucent,
                            boolean copiesOpaqueDepth, List<String> deviations) {
    /** A session without a plan: the pass runs whole. */
    public static final ShadowPassUse ALWAYS =
            new ShadowPassUse(Enabled.UNSET, List.of("(no plan)"), List.of(), true, true, List.of());

    private static final String KEY = "shadow.enabled";
    /** The one shadow target the translucent layer never reaches. */
    private static final String OPAQUE_DEPTH = "shadowtex1";
    private static final Set<PassComputePlan.Kind> SHADOW_READS = EnumSet.of(PassComputePlan.Kind.SHADOW_DEPTH,
            PassComputePlan.Kind.SHADOW_COMPARE, PassComputePlan.Kind.SHADOW_COLOR,
            PassComputePlan.Kind.SHADOW_COLOR_IMAGE);
    private static final Set<PassComputePlan.Kind> OUTSIDE_WRITES = EnumSet.of(PassComputePlan.Kind.PACK_IMAGE,
            PassComputePlan.Kind.TARGET_IMAGE, PassComputePlan.Kind.STORAGE_BUFFER);

    /** Iris's OptionalBoolean for {@code shadow.enabled}. */
    public enum Enabled { UNSET, TRUE, FALSE }

    public ShadowPassUse {
        enabled = enabled == null ? Enabled.UNSET : enabled;
        readers = readers == null ? List.of() : List.copyOf(readers);
        writers = writers == null ? List.of() : List.copyOf(writers);
        deviations = deviations == null ? List.of() : List.copyOf(deviations);
    }

    /** Whether a program or pass compute outside the shadow pass reads a shadow target. */
    public boolean mapRead() {
        return !readers.isEmpty();
    }

    /** Whether the shadow pass writes beyond the shadow targets. */
    public boolean sideEffect() {
        return !writers.isEmpty();
    }

    /** Whether the shadow pass runs: not switched off, and its map is read or it writes beyond its targets. */
    public boolean runs() {
        return enabled != Enabled.FALSE && (shadowMap() || sideEffect());
    }

    /** Whether the pack has a shadow map in Iris's sense, which turns vanilla entity shadows off. */
    public boolean replacesEntityShadows() {
        return enabled != Enabled.FALSE && shadowMap();
    }

    private boolean shadowMap() {
        return enabled == Enabled.TRUE || mapRead();
    }

    public static ShadowPassUse of(PackPlan plan, PassComputePlan computes) {
        if (plan == null) return ALWAYS;
        PassComputePlan passComputes = computes == null ? PassComputePlan.empty() : computes;
        List<String> deviations = new ArrayList<>();
        List<String> writers = shadowWriters(plan, passComputes);
        List<Read> reads = shadowReads(plan, passComputes);
        boolean seen = !writers.isEmpty() || reads.stream().anyMatch(read -> !read.target().equals(OPAQUE_DEPTH));
        boolean translucent = seen && plan.shadowCasters().translucent();
        boolean copied = reads.stream().anyMatch(read -> read.target().equals(OPAQUE_DEPTH)
                && (translucent || read.casting()));
        return new ShadowPassUse(enabled(plan.settings().propertyValues(), deviations),
                reads.stream().filter(Read::outsidePass).map(Read::reader).distinct().sorted().toList(),
                writers, translucent, copied, deviations);
    }

    /** {@code shadow.enabled}, read with both fallbacks: only an explicit value reads the same under each. */
    private static Enabled enabled(Map<String, String> properties, List<String> deviations) {
        String malformed = "SHADOW_DIRECTIVE_MALFORMED:" + KEY;
        boolean whenTrue = PackBooleanDirective.read(properties, KEY, true, deviations, malformed);
        boolean whenFalse = PackBooleanDirective.read(properties, KEY, false, new ArrayList<>(), malformed);
        if (whenTrue != whenFalse) return Enabled.UNSET;
        return whenTrue ? Enabled.TRUE : Enabled.FALSE;
    }

    /**
     * A shadow target that {@code reader}, a running program or pass compute with its symbol, samples: while the map
     * is drawn ({@code casting}), from a shadowcomp pass over the finished map, or outside the shadow pass.
     */
    private record Read(String reader, String target, boolean casting, boolean outsidePass) {}

    private static List<Read> shadowReads(PackPlan plan, PassComputePlan computes) {
        List<Read> reads = new ArrayList<>();
        plan.resources().bindings().values().stream().flatMap(List::stream)
                .filter(binding -> runs(plan, binding.program()))
                .filter(binding -> binding.kind() == PackResourceKind.SHADOW_DEPTH
                        || binding.kind() == PackResourceKind.SHADOW_COLOR)
                .forEach(binding -> reads.add(new Read(binding.program() + ":" + binding.sampler(),
                        binding.resourceKey(), FamilyAdapterRegistry.isShadowFamily(binding.program()),
                        !inShadowPass(binding.program()))));
        computes.computes().stream().filter(compute -> runs(plan, compute))
                .forEach(compute -> compute.bindings().stream().filter(binding -> SHADOW_READS.contains(binding.kind()))
                        .forEach(binding -> reads.add(new Read(compute.name() + ":" + binding.symbol(),
                                binding.resource(), false, !PassComputePlan.isShadowcomp(compute.pass())))));
        return reads;
    }

    private static List<String> shadowWriters(PackPlan plan, PassComputePlan computes) {
        PackAdvancedResourcePlan advanced = plan.advancedResources();
        Set<String> writers = new TreeSet<>();
        plan.activePrograms().stream().map(PackProgramPlan::name)
                .filter(name -> plan.shouldAttempt(name) && inShadowPass(name))
                .filter(name -> !advanced.graphicsImages(name).isEmpty() || !advanced.storageBuffers(name).isEmpty())
                .forEach(writers::add);
        computes.computes().stream()
                .filter(compute -> runs(plan, compute) && PassComputePlan.isShadowcomp(compute.pass()))
                .filter(compute -> compute.bindings().stream().map(PassComputePlan.Binding::kind)
                        .anyMatch(OUTSIDE_WRITES::contains))
                .forEach(compute -> writers.add(compute.name()));
        return List.copyOf(writers);
    }

    private static boolean runs(PackPlan plan, String program) {
        return program != null && !plan.isProgramDisabled(program) && plan.shouldAttempt(program);
    }

    private static boolean runs(PackPlan plan, PassComputePlan.PassCompute compute) {
        return compute.supported() && !plan.isProgramDisabled(compute.pass());
    }

    /** The shadow programs and the shadowcomp passes Iris runs with its shadow renderer. */
    private static boolean inShadowPass(String program) {
        return FamilyAdapterRegistry.isShadowFamily(program) || PassComputePlan.isShadowcomp(program);
    }
}
