// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import com.seibel.distanthorizons.api.enums.config.EDhApiGrassSideRendering;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiTerrainVertexFormat;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiTransparency;
import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.LodQuadBuilder;
import com.seibel.distanthorizons.core.dataObjects.render.textures.BlockRenderRegistry;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IClientLevelWrapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What Distant Horizons builds in Chimera's format while a pack draws, beside what it builds in Iris's. */
final class PackLodSettingsTest {
    private static final EDhApiTerrainVertexFormat CHIMERAS =
            EDhApiTerrainVertexFormat.INDEXED_POS_TEXTURE_SIZE_COLORS_OFFSET_BLOCK_MATERIAL_META;
    private static final EDhApiTerrainVertexFormat IRISES =
            EDhApiTerrainVertexFormat.POS_META_COLOR_MATERIAL_NORMAL_TEXTURE;

    private final PackLodSettings settings = new PackLodSettings();

    @AfterEach
    void giveBack() {
        settings.release();
        Config.Client.Advanced.Graphics.Quality.grassSideRendering.setWithoutSaving(
                EDhApiGrassSideRendering.GRASS_TOP_BLOCK);
    }

    private static boolean models(EDhApiTerrainVertexFormat format) {
        return BlockRenderRegistry.modelsDrawnAtDetailLevel((byte) 0, new FormatOnly(format));
    }

    private static boolean grassLayers(EDhApiTerrainVertexFormat format) {
        IClientLevelWrapper level = (IClientLevelWrapper) Proxy.newProxyInstance(
                PackLodSettingsTest.class.getClassLoader(), new Class<?>[]{IClientLevelWrapper.class},
                (proxy, method, arguments) -> 1F);
        try (LodQuadBuilder builder = LodQuadBuilder.getBuilder(true, level, new FormatOnly(format), (byte) 0)) {
            return builder.drawsGrassTopBlock();
        }
    }

    @Test
    void onlyWhatIrissFormatHasIsBuilt() {
        assertFalse(models(IRISES) || grassLayers(IRISES));
        assertTrue(models(CHIMERAS) && grassLayers(CHIMERAS), "the reason to hold them");
        settings.hold();
        assertFalse(models(CHIMERAS) || grassLayers(CHIMERAS));
        // the side Iris's format shows for the same choice
        assertEquals(EDhApiGrassSideRendering.FADE_TO_DIRT,
                Config.Client.Advanced.Graphics.Quality.grassSideRendering.get());
        settings.release();
        assertTrue(models(CHIMERAS) && grassLayers(CHIMERAS));
        assertEquals(-1, Config.Client.Advanced.Graphics.Culling.overdrawPrevention.get());
    }

    @Test
    void theOtherGrassSidesAreThePlayers() {
        var grass = Config.Client.Advanced.Graphics.Quality.grassSideRendering;
        grass.setWithoutSaving(EDhApiGrassSideRendering.AS_DIRT);
        settings.hold();
        assertEquals(EDhApiGrassSideRendering.AS_DIRT, grass.get());
        grass.setWithoutSaving(EDhApiGrassSideRendering.GRASS_TOP_BLOCK);
        settings.hold();
        assertEquals(EDhApiGrassSideRendering.FADE_TO_DIRT, grass.get(), "chosen while the pack draws");
    }

    @Test
    void waterIsSeenThroughAndLodsStartWhereTheyDoBesideIris() {
        var transparency = Config.Client.Advanced.Graphics.Quality.transparency;
        var start = Config.Client.Advanced.Graphics.Culling.overdrawPrevention;
        transparency.setWithoutSaving(EDhApiTransparency.DISABLED);
        try {
            settings.hold();
            assertEquals(EDhApiTransparency.COMPLETE, transparency.get());
            assertEquals(0.2F, start.get());
            settings.release();
            assertEquals(EDhApiTransparency.DISABLED, transparency.get());
            start.setWithoutSaving(0.6F);
            settings.hold();
            assertEquals(0.6F, start.get(), "the player's own");
        } finally {
            transparency.setWithoutSaving(EDhApiTransparency.COMPLETE);
            start.setWithoutSaving(-1F);
        }
    }
}
