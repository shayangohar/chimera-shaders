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

/** {@code -Dchimera.dlss}, the DLSS key and the DLSS library players put in chimera/dlss. */
final class DlssTest {
    @Test
    void modesReadInAnyCase() {
        assertEquals(Ngx.Quality.QUALITY, Dlss.mode("quality"));
        assertEquals(Ngx.Quality.ULTRA_PERFORMANCE, Dlss.mode(" Ultra_Performance "));
        assertEquals(Ngx.Quality.DLAA, Dlss.mode("DLAA"));
    }

    @Test
    void noModeLeavesDlssOff() {
        assertNull(Dlss.mode(null));
        assertNull(Dlss.mode(""));
        assertNull(Dlss.mode("off"));
        assertNull(Dlss.mode("ultra"));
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
    void withoutNgxTheKeySaysWhyAndDlssStaysOff() {
        assertEquals(Dlss.Toggle.UNAVAILABLE, Dlss.toggle());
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
