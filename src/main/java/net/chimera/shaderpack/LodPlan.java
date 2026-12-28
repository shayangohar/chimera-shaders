// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Which of Distant Horizons' LODs a pack draws in one dimension. As in Iris a pack with neither dh_terrain nor
 * dh_water shows none; so does one whose terrain or water program Chimera cannot run, where Iris loads no pack.
 *
 * @param shipped whether the pack has a program for them, run or not
 * @param drawn whether the LODs draw, with dh_terrain and dh_water
 * @param generic whether beacons, other mods' boxes and, where {@code clouds} says so, clouds do, with dh_generic
 * @param clouds whether Distant Horizons' clouds do: neither the pack nor its choice for the game's switches them off
 * @param shadows whether the LODs cast shadows, with dh_shadow, which a pack may switch off
 * @param farShadows whether all that may cast is culled by a view as long as the LODs', which Iris does only for a pack
 *     that asks for their shadows outright
 * @param refused the programs the pack ships and enables that do not run
 */
public record LodPlan(boolean shipped, boolean drawn, boolean generic, boolean clouds, boolean shadows,
                      boolean farShadows, List<String> refused) {
    public static final String MISSING = "LOD_PROGRAMS_MISSING";
    /** dh_shadow, in a pack that draws no LODs or has them cast none. */
    public static final String NO_SHADOWS = "LOD_SHADOWS_OFF";
    private static final LodPlan NONE = new LodPlan(false, false, false, false, false, false, List.of());

    static LodPlan of(PackPlan plan) {
        if (!PackEngineDefines.distantHorizons()) return NONE;
        boolean shipped = resolved(plan, LodProgram.TERRAIN) || resolved(plan, LodProgram.WATER);
        boolean drawn = runs(plan, LodProgram.TERRAIN) && runs(plan, LodProgram.WATER);
        boolean shadows = drawn && dhShadow(plan, true) && runs(plan, LodProgram.SHADOW);
        boolean generic = drawn && runs(plan, LodProgram.GENERIC);
        return new LodPlan(shipped, drawn, generic, generic && drawsClouds(plan), shadows,
                shadows && dhShadow(plan, false),
                Stream.of(LodProgram.values()).filter(program -> resolved(plan, program) && !runs(plan, program))
                        .map(LodProgram::programName).toList());
    }

    private static boolean dhShadow(PackPlan plan, boolean unset) {
        return PackBooleanDirective.read(plan.settings().propertyValues(), "dhShadow.enabled", unset,
                new ArrayList<>(), "");
    }

    /** Iris's DHCompatInternal.avoidRenderingClouds, turned round. */
    private static boolean drawsClouds(PackPlan plan) {
        String own = plan.settings().propertyValues().getOrDefault("dhClouds", "").trim();
        return switch (own) {
            case "off" -> false;
            case "on", "fancy" -> true;
            default -> !"off".equals(plan.cloudSetting());
        };
    }

    /** Whether the pack ships and enables the program or the one it falls back to. */
    private static boolean resolved(PackPlan plan, LodProgram program) {
        PackProgramResolution resolution = plan.resolution().resolution(program.programName());
        return resolution != null && !resolution.selectedProgram().isEmpty();
    }

    private static boolean runs(PackPlan plan, LodProgram program) {
        return plan.shouldAttempt(program.programName());
    }

    /**
     * Whether a program that can run after the LODs' water reads their depth without it (dhDepthTex1). Until then both
     * depths are the same image, and no copy is needed.
     */
    public static boolean readsOpaqueDepth(PackPlan plan) {
        return plan.resources().bindings().entrySet().stream().anyMatch(program -> followsWater(program.getKey())
                && program.getValue().stream().anyMatch(binding -> binding.kind() == PackResourceKind.LOD_DEPTH
                && binding.resourceKey().equals(PackResourcePlan.OPAQUE_DH_DEPTH)));
    }

    /** Whether {@code pass} can run between the LODs' water and the next frame's opaque LODs, or draws that water. */
    public static boolean followsWater(String pass) {
        LodProgram lod = LodProgram.forName(pass);
        return lod != null ? lod == LodProgram.WATER
                : !pass.startsWith("deferred") && !pass.startsWith("gbuffers_terrain");
    }
}
