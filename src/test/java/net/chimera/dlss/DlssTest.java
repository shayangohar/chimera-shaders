// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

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
    void withoutNgxDlssTurnedOnStaysOffAndSaysWhy() {
        Dlss.configure(DlssSettings.DEFAULT.withEnabled(true));
        assertFalse(Dlss.on());
        assertNull(Dlss.quality());
        assertEquals("Vulkan is not up yet", Dlss.unavailable());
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
