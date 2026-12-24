// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.vulkanmod.render.vertex.TerrainRenderType;
import org.junit.jupiter.api.Test;

/** Ships draw and cast with the program the world's own blocks of the layer take. */
final class ShipLaneTest {
    private static final List<TerrainRenderType> LAYERS = List.of(TerrainRenderType.CUTOUT_MIPPED,
            TerrainRenderType.CUTOUT, TerrainRenderType.TRANSLUCENT);

    @Test
    void theViewDrawsWaterApart() {
        assertEquals(ShipLane.WATER, ShipLane.of(TerrainRenderType.TRANSLUCENT, false));
        assertEquals(ShipLane.TERRAIN, ShipLane.of(TerrainRenderType.CUTOUT_MIPPED, false));
        assertEquals(ShipLane.TERRAIN, ShipLane.of(TerrainRenderType.CUTOUT, false));
    }

    @Test
    void shadowsPickAsTheWorldDoesInWhateverOrderProgramsInstall() {
        for (List<String> installed : List.of(List.of("shadow"),
                List.of("shadow", "shadow_cutout"), List.of("shadow_cutout", "shadow"),
                List.of("shadow", "shadow_water"), List.of("shadow_water", "shadow"),
                List.of("shadow_water", "shadow", "shadow_cutout"))) {
            PackPipelineSet pipelines = new PackPipelineSet();
            Map<String, LaneVariants> programs = new HashMap<>();
            for (String name : installed) {
                LaneVariants variants = new LaneVariants(variant -> null, LoadWait.GAME);
                programs.put(name, variants);
                pipelines.putShipShadow(name, variants);
            }
            for (TerrainRenderType layer : LAYERS) {
                assertSame(PackShadowPass.shadowTerrainProgram(layer, programs.get("shadow"),
                                programs.get("shadow_cutout"), programs.get("shadow_water")),
                        pipelines.ships.get(ShipLane.of(layer, true)), layer + " with " + installed);
            }
        }
    }
}
