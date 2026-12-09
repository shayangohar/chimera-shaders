// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.chimera.config.Upscaling;
import net.chimera.dlss.DlssMode;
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

/** The Performance page offers every method, mode and model, each with a name and a tooltip. */
final class PerformancePageTest {
    @Test
    void everyModeAndModelIsOffered() {
        assertEquals(List.of(DlssMode.values()), List.of(PerformancePage.MODES));
        assertEquals(DlssMode.AUTO, PerformancePage.MODES[0], "Auto first");
        assertEquals(EnumSet.allOf(Ngx.Preset.class), EnumSet.copyOf(List.of(PerformancePage.MODELS)));
        assertEquals(Ngx.Preset.values().length, PerformancePage.MODELS.length);
        assertEquals(Ngx.Preset.AUTO, PerformancePage.MODELS[0], "Auto first");
    }

    @Test
    void everyChoiceExplainsItself() throws IOException {
        JsonObject names = english();
        for (Upscaling method : Upscaling.values()) {
            String key = "options.chimera.upscaling." + lower(method);
            assertTrue(names.has(key) && names.has(key + ".tooltip"), key);
        }
        for (DlssMode mode : DlssMode.values()) {
            assertTrue(names.has("chimera.dlss.mode." + lower(mode)), lower(mode));
            assertTrue(names.has("options.chimera.dlss.mode." + lower(mode) + ".tooltip"), lower(mode));
        }
        for (Ngx.Preset model : Ngx.Preset.values()) {
            String key = "options.chimera.dlss.model." + lower(model);
            assertTrue(names.has(key) && names.has(key + ".tooltip"), key);
        }
        for (DlssPackOverrides.TaaState state : DlssPackOverrides.TaaState.values()) {
            String key = "options.chimera.dlss.pack." + lower(state);
            assertTrue(names.has(key), key);
        }
        for (String key : List.of("options.chimera.page.performance", "options.chimera.upscaling",
                "options.chimera.dlss.mode.auto.now", "options.chimera.dlss.model.auto.fp8",
                "options.chimera.dlss.model.auto.older", "options.chimera.dlss.failed",
                "options.chimera.dlss.sharpness", "options.chimera.dlss.sharpness.tooltip",
                "options.chimera.renderScale.dlss", "options.chimera.renderScale.shaderPack")) {
            assertTrue(names.has(key), key);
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
