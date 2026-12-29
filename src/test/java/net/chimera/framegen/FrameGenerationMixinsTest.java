// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class FrameGenerationMixinsTest {
    @Test
    void detectsWindowsFromOsName() {
        assertTrue(FrameGenerationMixins.isWindows("Windows 11"));
        assertTrue(FrameGenerationMixins.isWindows("Windows 10"));
        assertFalse(FrameGenerationMixins.isWindows("Mac OS X"));
        assertFalse(FrameGenerationMixins.isWindows("Darwin"));
        assertFalse(FrameGenerationMixins.isWindows("Linux"));
    }

    /** Mixin only logs a plugin it can't find, and then applies everything. */
    @Test
    void theConfigNamesThePlugin() throws IOException {
        assertEquals(FrameGenerationMixins.class.getName(), config().get("plugin").getAsString());
    }

    @Test
    void onlyFrameGenerationsMixinsNeedWindows() throws IOException {
        JsonObject config = config();
        int left = 0;
        for (var entry : config.getAsJsonArray("client")) {
            String name = entry.getAsString();
            String mixin = config.get("package").getAsString() + "." + name;
            assertTrue(FrameGenerationMixins.applies(mixin, true), name);
            assertEquals(!name.contains("FrameGeneration"), FrameGenerationMixins.applies(mixin, false), name);
            if (!FrameGenerationMixins.applies(mixin, false)) left++;
        }
        assertTrue(left > 0, "some are left out");
    }

    private static JsonObject config() throws IOException {
        try (var in = FrameGenerationMixins.class.getClassLoader().getResourceAsStream("chimera.mixins.json")) {
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }
}
