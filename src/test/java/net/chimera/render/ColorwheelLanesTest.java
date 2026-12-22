// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.render.shader.ChimeraEntityBridge.Family;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

/** A Colorwheel program the pack lacks draws with its base's, as in Colorwheel. */
final class ColorwheelLanesTest {
    private static LaneVariants lane() {
        return new LaneVariants(variant -> () -> null, new LoadWait(() -> false));
    }

    @Test
    void aMissingProgramDrawsWithItsBase() {
        LaneVariants gbuffers = lane();
        LaneVariants glint = lane();
        LaneVariants shadow = lane();
        Map<Family, LaneVariants> lanes = new EnumMap<>(Map.of(Family.COLORWHEEL, gbuffers,
                Family.COLORWHEEL_GLINT, glint, Family.COLORWHEEL_SHADOW, shadow));
        PackPipelineInstaller.lendColorwheelLanes(lanes);
        assertSame(gbuffers, lanes.get(Family.COLORWHEEL_TRANSLUCENT));
        assertSame(gbuffers, lanes.get(Family.COLORWHEEL_DAMAGED_BLOCK));
        assertSame(glint, lanes.get(Family.COLORWHEEL_GLINT), "the pack's own");
        assertSame(shadow, lanes.get(Family.COLORWHEEL_SHADOW_GLINT));
        assertNotSame(shadow, lanes.get(Family.COLORWHEEL_SHADOW_LIGHTNING), "Colorwheel gives it no base");
    }

    @Test
    void aPackWithoutColorwheelProgramsGetsNoLanes() {
        LaneVariants terrain = lane();
        Map<Family, LaneVariants> lanes = new EnumMap<>(Map.of(Family.TERRAIN, terrain));
        PackPipelineInstaller.lendColorwheelLanes(lanes);
        assertEquals(Set.of(Family.TERRAIN), lanes.keySet());
    }
}
