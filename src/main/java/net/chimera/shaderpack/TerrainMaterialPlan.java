// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * The bridge a terrain, water or shadow program takes and the optional vertex inputs it reads, merged pack-wide
 * into the one chunk layout.
 */
public record TerrainMaterialPlan(
        boolean modern,
        Set<TerrainVertexInputs> inputs,
        List<String> deviations
) {
    public TerrainMaterialPlan {
        inputs = inputs == null || inputs.isEmpty() ? Set.of() : Collections.unmodifiableSet(EnumSet.copyOf(inputs));
        deviations = deviations == null ? List.of() : deviations.stream().distinct().sorted().toList();
    }

    public static TerrainMaterialPlan legacy() {
        return new TerrainMaterialPlan(false, Set.of(), List.of());
    }

    /** Bytes per vertex: the host's 16, then a word per input. */
    public int stride() {
        return 16 + 4 * inputs.size();
    }

    /** This plan reading what its converted vertex stage declares. */
    public TerrainMaterialPlan reading(Set<TerrainVertexInputs> declared) {
        return new TerrainMaterialPlan(modern, declared, deviations);
    }

    /**
     * The program's plan: the legacy bridge for a terrain or water vertex stage it can serve, else the modern one. A
     * {@code jittered} stage reads DLSS's jitter uniform, which only the modern bridge serves.
     */
    public static TerrainMaterialPlan forProgram(
            String name,
            String vertexSource,
            String fragmentSource,
            boolean jittered
    ) {
        // a LOD's inputs are its own (LodStages), whatever its sources look like
        if (LodProgram.isLod(name)) return new TerrainMaterialPlan(true, Set.of(), List.of("LOD_VERTEX_INPUTS"));
        String lane = FamilyAdapterRegistry.laneProgram(name);
        if (!lane.equals("gbuffers_terrain") && !lane.equals("gbuffers_water") && !lane.equals("shadow")) {
            return legacy();
        }
        boolean supportedModern = lane.equals("shadow")
                ? TerrainVertexBridge.supportsModernShadow(vertexSource, fragmentSource)
                : TerrainVertexBridge.requiresExtendedTerrain(vertexSource)
                || TerrainVertexBridge.requiresExtendedTerrain(fragmentSource)
                || vertexSource != null && GlslVersion.supportedIfDeclared(vertexSource)
                && (jittered || TerrainVertexBridge.convertTerrainVertex(vertexSource, null, fragmentSource) == null);
        if (!supportedModern) {
            return legacy();
        }
        List<String> deviations = new ArrayList<>();
        deviations.add(lane.equals("gbuffers_water")
                ? "MODERN_WATER_VERTEX_BRIDGE"
                : lane.equals("shadow") ? "MODERN_SHADOW_VERTEX_BRIDGE"
                : "MODERN_TERRAIN_VERTEX_BRIDGE");
        deviations.add("TERRAIN_NORMAL_AUTHORITATIVE");
        deviations.add("TERRAIN_TANGENT_DERIVED_FALLBACK");
        return new TerrainMaterialPlan(true, Set.of(), deviations);
    }

    /** Every input either reads; a legacy program adds no deviations. */
    public TerrainMaterialPlan merge(TerrainMaterialPlan other) {
        if (other == null) {
            return this;
        }
        Set<TerrainVertexInputs> union = EnumSet.noneOf(TerrainVertexInputs.class);
        union.addAll(inputs);
        union.addAll(other.inputs());
        List<String> merged = new ArrayList<>(deviations);
        if (other.modern()) merged.addAll(other.deviations());
        return new TerrainMaterialPlan(modern || other.modern(), union, merged);
    }
}
