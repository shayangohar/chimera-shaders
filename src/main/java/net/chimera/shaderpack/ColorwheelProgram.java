// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.Map;
import java.util.TreeMap;

/**
 * Colorwheel's programs (clrwl_*), a pack's own programs for Flywheel's instances, as its ClrwlProgramId lists them.
 * Each plans on the lane of the Iris program it stands in for, and a missing one draws with its base.
 */
public enum ColorwheelProgram {
    GBUFFERS("clrwl_gbuffers", "gbuffers_terrain", null),
    GBUFFERS_ADDITIVE("clrwl_gbuffers_additive", "gbuffers_terrain", GBUFFERS),
    GBUFFERS_GLINT("clrwl_gbuffers_glint", "gbuffers_terrain", GBUFFERS),
    GBUFFERS_LIGHTNING("clrwl_gbuffers_lightning", "gbuffers_terrain", GBUFFERS),
    GBUFFERS_TRANSLUCENT("clrwl_gbuffers_translucent", "gbuffers_water", GBUFFERS),
    GBUFFERS_DAMAGEDBLOCK("clrwl_gbuffers_damagedblock", "gbuffers_terrain", GBUFFERS),
    SHADOW("clrwl_shadow", "shadow", null),
    SHADOW_ADDITIVE("clrwl_shadow_additive", "shadow", SHADOW),
    SHADOW_GLINT("clrwl_shadow_glint", "shadow", SHADOW),
    // Colorwheel gives it no base; without it, lightning casts with the pack's ordinary shadow programs
    SHADOW_LIGHTNING("clrwl_shadow_lightning", "shadow", null),
    SHADOW_TRANSLUCENT("clrwl_shadow_translucent", "shadow", SHADOW);

    /** The version of the Colorwheel contract Chimera follows, 1.3.3, as Colorwheel formats it. */
    static final String VERSION = "10303";

    private static final Map<String, ColorwheelProgram> BY_NAME = byName();

    private final String programName;
    private final String laneProgram;
    private final ColorwheelProgram base;

    ColorwheelProgram(String programName, String laneProgram, ColorwheelProgram base) {
        this.programName = programName;
        this.laneProgram = laneProgram;
        this.base = base;
    }

    /** The program named {@code name}, or null for any other. */
    public static ColorwheelProgram forName(String name) {
        return name == null ? null : BY_NAME.get(name);
    }

    public static boolean isColorwheel(String name) {
        return forName(name) != null;
    }

    public String programName() {
        return programName;
    }

    /** The Iris program on whose lane this one plans: gbuffers_terrain, gbuffers_water or shadow. */
    public String laneProgram() {
        return laneProgram;
    }

    /** The program that draws in this one's place when the pack lacks it, or null. */
    public ColorwheelProgram base() {
        return base;
    }

    public boolean shadow() {
        return laneProgram.equals("shadow");
    }

    /** The phase its draws report as renderStage, as Colorwheel sets one for each of its passes. */
    public Phase phase() {
        if (this == GBUFFERS_DAMAGEDBLOCK) return Phase.CRUMBLING;
        return this == GBUFFERS_TRANSLUCENT || this == SHADOW_TRANSLUCENT ? Phase.TRANSLUCENT : Phase.SOLID;
    }

    /** The macros Colorwheel adds to Iris's standard environment. */
    static Map<String, String> macros() {
        Map<String, String> result = new TreeMap<>();
        result.put("HAS_COLORWHEEL", "1");
        result.put("COLORWHEEL_VERSION", VERSION);
        for (Phase phase : Phase.values()) {
            result.put("CLRWL_RENDER_STAGE_" + phase.name(), Integer.toString(phase.value()));
        }
        return result;
    }

    private static Map<String, ColorwheelProgram> byName() {
        Map<String, ColorwheelProgram> result = new TreeMap<>();
        for (ColorwheelProgram program : values()) {
            result.put(program.programName, program);
        }
        return Map.copyOf(result);
    }

    /** Colorwheel's ClrwlRenderingPhase. Shaders read the values, so the order is fixed. */
    public enum Phase {
        SOLID, TRANSLUCENT, OIT_DEPTH_RANGE, OIT_COEFFICIENTS, OIT_ACCUMULATE, OIT_COMPOSITE, CRUMBLING,
        STAGING_BUFFER_FLUSH, INDIRECT_DEPTH_PYRAMID, INDIRECT_CULL, INDIRECT_CULL_APPLY, INDIRECT_CULL_RESET,
        INDIRECT_CULL_TRANSFORM;

        /** The renderStage value: the ordinal past Iris's and other mods' stages. */
        public int value() {
            return 110800 + ordinal();
        }
    }
}
