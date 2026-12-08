// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.chimera.dlss.Ngx;
import net.chimera.shaderpack.DlssPackOverrides;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The DLSS page offers every mode and model, each with a name and a tooltip. */
final class DlssSettingsPageTest {
    @Test
    void everyModeAndModelIsOffered() {
        assertEquals(EnumSet.allOf(Ngx.Quality.class), EnumSet.copyOf(List.of(DlssSettingsPage.MODES)));
        assertEquals(Ngx.Quality.values().length, DlssSettingsPage.MODES.length);
        assertEquals(EnumSet.allOf(Ngx.Preset.class), EnumSet.copyOf(List.of(DlssSettingsPage.MODELS)));
        assertEquals(Ngx.Preset.values().length, DlssSettingsPage.MODELS.length);
    }

    @Test
    void everyChoiceExplainsItself() throws IOException {
        JsonObject names = english();
        for (Ngx.Quality mode : Ngx.Quality.values()) {
            String key = mode.name().toLowerCase(Locale.ROOT);
            assertTrue(names.has("chimera.dlss.mode." + key), key);
            assertTrue(names.has("options.chimera.dlss.mode." + key + ".tooltip"), key);
        }
        for (Ngx.Preset model : Ngx.Preset.values()) {
            String key = "options.chimera.dlss.model." + model.name().toLowerCase(Locale.ROOT);
            assertTrue(names.has(key) && names.has(key + ".tooltip"), key);
        }
        for (DlssPackOverrides.TaaState state : DlssPackOverrides.TaaState.values()) {
            String key = "options.chimera.dlss.pack." + state.name().toLowerCase(Locale.ROOT);
            assertTrue(names.has(key), key);
        }
    }

    private static JsonObject english() throws IOException {
        try (InputStream stream = DlssSettingsPageTest.class.getResourceAsStream("/assets/chimera/lang/en_us.json")) {
            return JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }
}
