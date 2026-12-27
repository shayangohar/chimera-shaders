// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Distant Horizons' programs (dh_*), with which a pack draws its LODs. They count only while Distant Horizons draws
 * ({@link PackEngineDefines#distantHorizons}); without it they are names no lane serves, as they always were.
 */
public enum LodProgram {
    TERRAIN("dh_terrain", "gbuffers_terrain", PackBlendPlan.Mode.OFF),
    WATER("dh_water", "gbuffers_water", PackBlendPlan.Mode.TRANSLUCENT),
    /** Clouds, beacons and the boxes other mods add, which Distant Horizons blends. */
    GENERIC("dh_generic", "gbuffers_terrain", PackBlendPlan.Mode.TRANSLUCENT),
    SHADOW("dh_shadow", "shadow", null);

    private static final Map<String, LodProgram> BY_NAME = Arrays.stream(values())
            .collect(Collectors.toUnmodifiableMap(LodProgram::programName, Function.identity()));

    private final String programName;
    private final String laneProgram;
    private final PackBlendPlan.Mode blend;

    LodProgram(String programName, String laneProgram, PackBlendPlan.Mode blend) {
        this.programName = programName;
        this.laneProgram = laneProgram;
        this.blend = blend;
    }

    /** The program named {@code name}; null for any other, and for every name without Distant Horizons. */
    public static LodProgram forName(String name) {
        return name == null || !PackEngineDefines.distantHorizons() ? null : BY_NAME.get(name);
    }

    public static boolean isLod(String name) {
        return forName(name) != null;
    }

    public String programName() {
        return programName;
    }

    /** The program whose outputs, samplers and descriptors this one shares: terrain's, water's or shadow's. */
    public String laneProgram() {
        return laneProgram;
    }

    public boolean shadow() {
        return this == SHADOW;
    }

    /**
     * The blend of its draws where the pack sets none: Distant Horizons' own, since Iris's ProgramId names none. Null
     * for dh_shadow, with which it blends water alone.
     */
    PackBlendPlan.Mode blend() {
        return blend;
    }
}
