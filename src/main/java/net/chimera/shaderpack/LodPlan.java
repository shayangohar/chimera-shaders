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
 * @param generic whether clouds, beacons and other mods' boxes do, with dh_generic
 * @param shadows whether the LODs cast shadows, with dh_shadow, which a pack may switch off
 * @param refused the programs the pack ships and enables that do not run
 */
public record LodPlan(boolean shipped, boolean drawn, boolean generic, boolean shadows, List<String> refused) {
    static final String MISSING = "LOD_PROGRAMS_MISSING";
    private static final LodPlan NONE = new LodPlan(false, false, false, false, List.of());

    static LodPlan of(PackPlan plan) {
        if (!PackEngineDefines.distantHorizons()) return NONE;
        boolean shipped = resolved(plan, LodProgram.TERRAIN) || resolved(plan, LodProgram.WATER);
        boolean drawn = runs(plan, LodProgram.TERRAIN) && runs(plan, LodProgram.WATER);
        boolean castsShadows = PackBooleanDirective.read(plan.settings().propertyValues(), "dhShadow.enabled", true,
                new ArrayList<>(), "");
        return new LodPlan(shipped, drawn, drawn && runs(plan, LodProgram.GENERIC),
                drawn && castsShadows && runs(plan, LodProgram.SHADOW),
                Stream.of(LodProgram.values()).filter(program -> resolved(plan, program) && !runs(plan, program))
                        .map(LodProgram::programName).toList());
    }

    /** Whether the pack ships and enables the program or the one it falls back to. */
    private static boolean resolved(PackPlan plan, LodProgram program) {
        PackProgramResolution resolution = plan.resolution().resolution(program.programName());
        return resolution != null && !resolution.selectedProgram().isEmpty();
    }

    private static boolean runs(PackPlan plan, LodProgram program) {
        return plan.shouldAttempt(program.programName());
    }
}
