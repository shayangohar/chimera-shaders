// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * What the shadow pass may leave out, though Iris draws it, without changing what the frame shows.
 * A cut needs shadow programs that do nothing but draw into the map, with the world the shape it has. The reason one is
 * off is null when it is on.
 *
 * @param facesOff    why quads turned away from the light, which the pipelines cull, are still sent
 * @param sectionsOff why sections whose shadow falls past the last terrain in view are still drawn
 * @param castersOff  why entities are still drawn that solid ground keeps the light from
 * @param lodsOff     why Distant Horizons' LODs are drawn whole, turned away or not and whatever their heights
 */
public record ShadowTerrainCuts(String facesOff, String sectionsOff, String castersOff, String lodsOff) {
    public static final ShadowTerrainCuts NONE = new ShadowTerrainCuts("no pack", "no pack", "no pack", "no pack");

    public boolean faces() {
        return facesOff == null;
    }

    public boolean sections() {
        return sectionsOff == null;
    }

    public boolean casters() {
        return castersOff == null;
    }

    public boolean lods() {
        return lodsOff == null;
    }

    public static ShadowTerrainCuts of(PackPlan plan, PassComputePlan computes) {
        if (plan == null) return NONE;
        // a pack that turns the camera's culling off, or keeps a zone from it, reads terrain some other way
        ShadowCullingPlan.State culling = plan.shadowCulling().state();
        String all = culling == ShadowCullingPlan.State.SAFE_ZONE || culling == ShadowCullingPlan.State.DISTANCE
                ? "shadow.culling is " + culling : null;
        String opaque = drawn(plan, "shadow_cutout") ? "shadow_cutout" : "shadow";
        String faces = all != null ? all : beyondTheMap(plan, opaque);
        String sections = faces;
        if (sections == null && drawn(plan, "shadow_water")) sections = beyondTheMap(plan, "shadow_water");
        if (sections == null && runsShadowcomp(plan, computes)) sections = "shadowcomp reads the whole map";
        // the map holds nothing of them, so whatever reads all of it finds the same
        String casters = faces != null ? faces : beyondTheMap(plan, "shadow_entities");
        String lods = !plan.lods().shadows() ? "they cast none"
                : all != null ? all : beyondTheMap(plan, LodProgram.SHADOW.programName());
        if (lods == null && runsShadowcomp(plan, computes)) lods = "shadowcomp reads the whole map";
        return new ShadowTerrainCuts(faces, sections, casters, lods);
    }

    private static boolean drawn(PackPlan plan, String program) {
        return plan.activePrograms().stream().anyMatch(active -> active.name().equals(program))
                && !plan.isProgramDisabled(program) && plan.shouldAttempt(program);
    }

    /** What {@code program} does besides drawing its quads into the shadow map, or null. */
    private static String beyondTheMap(PackPlan plan, String program) {
        PackAdvancedResourcePlan advanced = plan.advancedResources();
        if (!advanced.graphicsImages(program).isEmpty()) return program + " stores to images";
        if (!advanced.storageBuffers(program).isEmpty()) return program + " binds storage buffers";
        for (PackProgramPlan active : plan.activePrograms()) {
            if (!active.name().equals(program)) continue;
            List<BetweenStages.Stage> between = active.betweenStages().present();
            if (!between.isEmpty()) return program + " has a " + between.getFirst().name() + " stage";
            if (bendsTheWorld(active.convertedVertex())) return program + " bends the world";
        }
        return null;
    }

    /** Some packs can bend far ground, which moves its shadows. With that off, none of the names appears twice. */
    private static boolean bendsTheWorld(String vertex) {
        Set<String> declared = new HashSet<>();
        return GlslTokenRewriter.containsIdentifier(vertex, name -> {
            String lower = name.toLowerCase(Locale.ROOT);
            return (lower.contains("curvature") || lower.contains("mirrordimension")) && !declared.add(name);
        });
    }

    private static boolean runsShadowcomp(PackPlan plan, PassComputePlan computes) {
        return plan.activePrograms().stream().map(PackProgramPlan::name)
                .anyMatch(name -> PassComputePlan.isShadowcomp(name) && drawn(plan, name))
                || computes != null && computes.computes().stream()
                .anyMatch(compute -> PassComputePlan.isShadowcomp(compute.pass()) && compute.supported()
                        && !plan.isProgramDisabled(compute.pass()));
    }
}
