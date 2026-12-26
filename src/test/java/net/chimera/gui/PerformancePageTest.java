// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.chimera.config.ObjectMotion;
import net.chimera.config.Upscaling;
import net.chimera.dlss.Ngx;
import net.chimera.framegen.FrameGenerationSettings;
import net.chimera.framegen.ReflexMode;
import net.chimera.fsr.FsrVersion;
import net.chimera.shaderpack.DlssPackOverrides;
import net.chimera.upscale.UpscaleMode;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The Performance page offers every method, mode and model, each with a name and a tooltip. */
final class PerformancePageTest {
    /** The page cycles through each enum in its order. */
    @Test
    void autoComesFirst() {
        assertEquals(UpscaleMode.AUTO, UpscaleMode.values()[0]);
        assertEquals(List.of(Ngx.Preset.AUTO, Ngx.Preset.K, Ngx.Preset.M, Ngx.Preset.L),
                List.of(Ngx.Preset.values()));
        assertEquals(FsrVersion.AUTO, FsrVersion.values()[0]);
    }

    /**
     * The page shows the saved setting even where Frame Generation can't run, so a setting left on can be seen and
     * turned off, and never more frames than the GPU makes.
     */
    @Test
    void theFrameMultiplierShowsWhatIsSaved() {
        FrameGenerationSettings four = new FrameGenerationSettings(true, 4, ReflexMode.ON);
        assertEquals(4, FrameGenerationOptions.frames(four, 6));
        assertEquals(2, FrameGenerationOptions.frames(four, 2), "a GPU that makes one frame");
        assertEquals(0, FrameGenerationOptions.frames(new FrameGenerationSettings(false, 4, ReflexMode.ON), 6));
    }

    /** Beside Frame Generation, which holds Reflex on, a saved Off shows as On; alone, Reflex shows as saved. */
    @Test
    void reflexShowsOnBesideFrameGeneration() {
        assertEquals(ReflexMode.ON, FrameGenerationOptions.reflex(ReflexMode.OFF, true));
        assertEquals(ReflexMode.BOOST, FrameGenerationOptions.reflex(ReflexMode.BOOST, true));
        assertEquals(ReflexMode.OFF, FrameGenerationOptions.reflex(ReflexMode.OFF, false));
        assertEquals(ReflexMode.ON, FrameGenerationOptions.reflex(ReflexMode.ON, false));
    }

    /** Until the GPU has said what it makes, a saved 4x stays on offer, so Off and back on doesn't lose it. */
    @Test
    void aSavedMultiplierStaysOnOfferUntilTheGpuHasSpoken() {
        FrameGenerationSettings four = new FrameGenerationSettings(true, 4, ReflexMode.ON);
        assertEquals(4, FrameGenerationOptions.most(false, 2, 2, four));
        assertEquals(2, FrameGenerationOptions.most(true, 2, 6, four), "the GPU makes one frame");
        assertEquals(6, FrameGenerationOptions.most(true, 6, 2, four));
        FrameGenerationSettings off = new FrameGenerationSettings(false, 2, ReflexMode.ON);
        assertEquals(2, FrameGenerationOptions.most(false, 2, 2, off));
        assertEquals(6, FrameGenerationOptions.most(false, 2, 6, off), "what the GPU said in an earlier session");
    }

    /** The Advanced page shows the mip bias offset in levels. */
    @Test
    void theMipBiasOffsetReadsInLevels() {
        assertEquals("-1.00", AdvancedPage.mipBiasText(-4).getString());
        assertEquals("+0.25", AdvancedPage.mipBiasText(1).getString());
    }

    @Test
    void theShaderCacheLimitReadsInMegabytes() {
        assertEquals("64 MB", PerformancePage.megabytesText(64).getString());
        assertEquals("1 GB", PerformancePage.megabytesText(1024).getString());
        assertEquals("OFF", PerformancePage.megabytesText(0).getString());
    }

    @Test
    void everyChoiceExplainsItself() throws IOException {
        JsonObject names = english();
        for (Upscaling method : Upscaling.values()) {
            String key = "options.chimera.upscaling." + lower(method);
            assertTrue(names.has(key) && names.has(key + ".tooltip"), key);
        }
        for (UpscaleMode mode : UpscaleMode.values()) {
            for (String method : List.of("dlss", "fsr")) {
                assertTrue(names.has("chimera." + method + ".mode." + lower(mode)), method + " " + lower(mode));
                assertTrue(names.has("options.chimera." + method + ".mode." + lower(mode) + ".tooltip"),
                        method + " " + lower(mode));
            }
        }
        for (Ngx.Preset model : Ngx.Preset.values()) {
            String key = "options.chimera.dlss.model." + lower(model);
            assertTrue(names.has(key) && names.has(key + ".tooltip"), key);
        }
        for (FsrVersion version : FsrVersion.values()) {
            String key = "options.chimera.fsr.version." + lower(version);
            assertTrue(names.has(key) && names.has(key + ".tooltip"), key);
        }
        for (ObjectMotion motion : ObjectMotion.values()) {
            String key = "options.chimera.dlss.objectMotion." + lower(motion);
            assertTrue(names.has(key) && names.has(key + ".tooltip"), key);
        }
        for (String key : List.of("options.chimera.page.advanced", "options.chimera.dlss.objectMotion",
                "options.chimera.dlss.mipBias", "options.chimera.dlss.mipBias.default",
                "options.chimera.dlss.mipBias.tooltip", "options.chimera.dlss.packTaa",
                "options.chimera.dlss.packTaa.tooltip", "options.chimera.flywheel",
                "options.chimera.flywheel.tooltip", "options.chimera.flywheel.block", "chimera.flywheel.stopped")) {
            assertTrue(names.has(key), key);
        }
        for (DlssPackOverrides.TaaState state : DlssPackOverrides.TaaState.values()) {
            String key = "options.chimera.dlss.pack." + lower(state);
            assertTrue(names.has(key), key);
        }
        for (String key : List.of("options.chimera.page.performance", "options.chimera.upscaling",
                "options.chimera.optimizations", "options.chimera.terrainFaceCulling",
                "options.chimera.terrainFaceCulling.tooltip",
                "options.chimera.shadowTerrainCulling", "options.chimera.shadowTerrainCulling.tooltip",
                "options.chimera.terrainDepthFirst", "options.chimera.terrainDepthFirst.tooltip",
                "options.chimera.terrainDepthFirst.off", "options.chimera.terrainDepthFirst.auto",
                "options.chimera.terrainDepthFirst.on",
                "options.chimera.hiddenTerrainCulling", "options.chimera.hiddenTerrainCulling.tooltip",
                "options.chimera.hiddenTerrainCulling.card", "options.chimera.hiddenTerrainCulling.indirect",
                "options.chimera.fastChunkLoading", "options.chimera.fastChunkLoading.tooltip",
                "options.chimera.dlss.mode.auto.now", "options.chimera.dlss.model.auto.fp8",
                "options.chimera.dlss.model.auto.older", "options.chimera.upscaling.failed",
                "options.chimera.dlss.mode", "options.chimera.fsr.mode", "options.chimera.dlss.sharpness",
                "options.chimera.dlss.sharpness.tooltip", "options.chimera.fsr.sharpness.tooltip",
                "options.chimera.renderScale.dlss", "options.chimera.renderScale.shaderPack")) {
            assertTrue(names.has(key), key);
        }
    }

    /** A good point, a bad one and a note each start a line, in their own colour. */
    @Test
    void everyPointHasItsColour() throws IOException {
        JsonObject names = english();
        int points = 0;
        for (String key : names.keySet()) {
            for (String line : names.get(key).getAsString().split("\n")) {
                if (!line.contains("[+]") && !line.contains("[-]") && !line.contains("[*]")) continue;
                assertTrue(line.matches("\u00a7(a\\[\\+]|c\\[-]|e\\[\\*])\u00a7r \\S.*[^.]"), key + ": " + line);
                points++;
            }
        }
        assertTrue(points > 0);
    }

    /** The download row and the licence screen build their keys from each source's stem. */
    @Test
    void everyDownloadExplainsItself() throws IOException {
        JsonObject names = english();
        for (String source : List.of("dlss", "frameGeneration", "fsr")) {
            for (String part : List.of("", ".tooltip", ".download", ".downloading", ".retry", ".failed", ".terms",
                    ".accept", ".read")) {
                String key = "options.chimera." + source + ".library" + part;
                assertTrue(names.has(key), key);
            }
        }
    }

    private static String lower(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }

    private static JsonObject english() throws IOException {
        try (InputStream stream = PerformancePageTest.class.getResourceAsStream("/assets/chimera/lang/en_us.json")) {
            return JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }
}
