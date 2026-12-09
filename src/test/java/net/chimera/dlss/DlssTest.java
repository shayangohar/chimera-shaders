// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import net.chimera.config.ObjectMotion;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.system.Platform;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The player's DLSS settings, the model hint and the DLSS library players put in chimera/dlss. */
final class DlssTest {
    /** NVSDK_NGX_DLSS_Hint_Render_Preset in nvsdk_ngx_defs.h. */
    @Test
    void eachModelIsNvidiasPreset() {
        assertEquals(0, Ngx.Preset.AUTO.value);
        assertEquals(11, Ngx.Preset.K.value);
        assertEquals(12, Ngx.Preset.L.value);
        assertEquals(13, Ngx.Preset.M.value);
    }

    /** NVSDK_NGX_Parameter_DLSS_Hint_Render_Preset_* in nvsdk_ngx_defs.h. */
    @Test
    void eachModeHasItsModelHint() {
        assertEquals("DLSS.Hint.Render.Preset.DLAA", DlssFeature.presetHint(Ngx.Quality.DLAA));
        assertEquals("DLSS.Hint.Render.Preset.Quality", DlssFeature.presetHint(Ngx.Quality.QUALITY));
        assertEquals("DLSS.Hint.Render.Preset.Balanced", DlssFeature.presetHint(Ngx.Quality.BALANCED));
        assertEquals("DLSS.Hint.Render.Preset.Performance", DlssFeature.presetHint(Ngx.Quality.PERFORMANCE));
        assertEquals("DLSS.Hint.Render.Preset.UltraPerformance",
                DlssFeature.presetHint(Ngx.Quality.ULTRA_PERFORMANCE));
    }

    @Test
    void theLibraryIsFoundByName(@TempDir Path folder) throws IOException {
        assertFalse(Dlss.hasLibrary(folder));
        Files.createFile(folder.resolve("readme.txt"));
        assertFalse(Dlss.hasLibrary(folder));
        Files.createFile(folder.resolve(Platform.get() == Platform.LINUX
                ? "libnvidia-ngx-dlss.so.310.4.0" : "NVNGX_DLSS.DLL"));
        assertTrue(Dlss.hasLibrary(folder));
    }

    @Test
    void aMissingFolderHasNoLibrary(@TempDir Path folder) {
        assertFalse(Dlss.hasLibrary(folder.resolve("absent")));
    }

    @Test
    void withoutNgxDlssPickedStaysOffAndSaysWhy() {
        Dlss.configure(new DlssSettings(true, DlssMode.AUTO, Ngx.Preset.AUTO, 0));
        assertFalse(Dlss.on());
        assertFalse(Dlss.running());
        assertEquals("Vulkan is not up yet", Dlss.unavailable());
    }

    /** NVIDIA's RTX UI guidelines by output pixels, with DLAA where they turn DLSS off; a picked mode stays. */
    @Test
    void autoModeFollowsNvidiasTable() {
        assertEquals(Ngx.Quality.DLAA, DlssMode.AUTO.quality(1600, 900), "below 1080p");
        assertEquals(Ngx.Quality.QUALITY, DlssMode.AUTO.quality(1920, 1080));
        assertEquals(Ngx.Quality.QUALITY, DlssMode.AUTO.quality(2560, 1440));
        assertEquals(Ngx.Quality.PERFORMANCE, DlssMode.AUTO.quality(3440, 1440), "ultrawide 1440p");
        assertEquals(Ngx.Quality.PERFORMANCE, DlssMode.AUTO.quality(3840, 2160));
        assertEquals(Ngx.Quality.ULTRA_PERFORMANCE, DlssMode.AUTO.quality(5120, 2880));
        assertEquals(Ngx.Quality.ULTRA_PERFORMANCE, DlssMode.AUTO.quality(7680, 4320));
        assertEquals(Ngx.Quality.DLAA, DlssMode.DLAA.quality(7680, 4320));
        assertEquals(Ngx.Quality.BALANCED, DlssMode.BALANCED.quality(1280, 720));
    }

    /** Off, Auto, Quality, Balanced, Performance, Ultra Performance, DLAA in NVIDIA's guidelines. */
    @Test
    void modesComeInNvidiasOrder() {
        assertEquals(List.of(DlssMode.AUTO, DlssMode.QUALITY, DlssMode.BALANCED, DlssMode.PERFORMANCE,
                DlssMode.ULTRA_PERFORMANCE, DlssMode.DLAA), List.of(DlssMode.values()));
    }

    /** Sharpening is read each frame; only what DLSS's instance or render size depends on rebuilds them. */
    @Test
    void onlyWhatDlssRunsOnRebuildsIt() {
        DlssSettings quality = new DlssSettings(true, DlssMode.QUALITY, Ngx.Preset.AUTO, 0);
        assertTrue(quality.rebuildsFrom(null), "the first settings");
        assertFalse(new DlssSettings(true, DlssMode.QUALITY, Ngx.Preset.AUTO, 40).rebuildsFrom(quality), "sharper");
        assertTrue(new DlssSettings(false, DlssMode.QUALITY, Ngx.Preset.AUTO, 0).rebuildsFrom(quality), "off");
        assertTrue(new DlssSettings(true, DlssMode.DLAA, Ngx.Preset.AUTO, 0).rebuildsFrom(quality), "mode");
        assertTrue(new DlssSettings(true, DlssMode.QUALITY, Ngx.Preset.AUTO, 0, ObjectMotion.ALL, 0, true, false)
                .rebuildsFrom(quality), "post effects at render size split no longer");
        assertFalse(new DlssSettings(true, DlssMode.QUALITY, Ngx.Preset.K, 0).rebuildsFrom(quality),
                "a model only remakes the DLSS instance");
        assertEquals(100, new DlssSettings(true, DlssMode.QUALITY, Ngx.Preset.AUTO, 300).sharpness(), "held");
    }

    /** NVIDIA's chip IDs: Turing and Ampere below 0x2600, Ada and Blackwell from it. */
    @Test
    void rtx40AndNewerRunFp8() {
        assertFalse(DlssGpu.of("NVIDIA GeForce RTX 2080 Ti", 0x10DE, 0x1E04).fp8());
        assertFalse(DlssGpu.of("NVIDIA GeForce RTX 3060", 0x10DE, 0x2503).fp8());
        assertFalse(DlssGpu.of("NVIDIA RTX A4000", 0x10DE, 0x24B0).fp8());
        assertTrue(DlssGpu.of("NVIDIA GeForce RTX 4060", 0x10DE, 0x2882).fp8());
        assertTrue(DlssGpu.of("NVIDIA GeForce RTX 4090", 0x10DE, 0x2684).fp8());
        assertTrue(DlssGpu.of("NVIDIA GeForce RTX 5080", 0x10DE, 0x2C02).fp8());
        assertFalse(DlssGpu.of("AMD Radeon RX 7900 XTX", 0x1002, 0x744C).fp8());
    }

    /** Auto leaves NVIDIA's pick where FP8 runs M and L fast, and asks for K everywhere else. */
    @Test
    void autoModelSuitsTheGpu() {
        DlssGpu older = DlssGpu.of("NVIDIA GeForce RTX 3080", 0x10DE, 0x2206);
        DlssGpu newer = DlssGpu.of("NVIDIA GeForce RTX 5080", 0x10DE, 0x2C02);
        assertEquals(Ngx.Preset.K, Dlss.model(Ngx.Preset.AUTO, older));
        assertEquals(Ngx.Preset.AUTO, Dlss.model(Ngx.Preset.AUTO, newer));
        assertEquals(Ngx.Preset.M, Dlss.model(Ngx.Preset.M, older), "the player's pick stays");
        assertEquals(Ngx.Preset.L, Dlss.model(Ngx.Preset.L, newer));
        assertEquals(Ngx.Preset.AUTO, Dlss.model(Ngx.Preset.AUTO, null), "no GPU known");
    }

    /** NVSDK_NGX_Feature_Support_Result: the card first, then the driver, then the OS. */
    @Test
    void ngxSaysWhyTheGpuCantRunDlss() {
        assertNull(Dlss.unsupportedReason(0));
        assertNull(Dlss.unsupportedReason(1), "no check present");
        assertEquals("DLSS needs an NVIDIA RTX graphics card.", Dlss.unsupportedReason(4 | 2));
        assertEquals("DLSS needs a newer NVIDIA driver.", Dlss.unsupportedReason(2));
        assertEquals("DLSS needs a newer version of Windows.", Dlss.unsupportedReason(8));
    }

    @Test
    void eachModeHasAName() throws IOException {
        try (InputStream stream = DlssTest.class.getResourceAsStream("/assets/chimera/lang/en_us.json")) {
            JsonObject names = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8))
                    .getAsJsonObject();
            for (Ngx.Quality mode : Ngx.Quality.values()) {
                assertTrue(names.has("chimera.dlss.mode." + mode.name().toLowerCase(Locale.ROOT)), mode.name());
            }
        }
    }
}
