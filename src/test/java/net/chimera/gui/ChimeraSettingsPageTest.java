// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import com.google.gson.JsonObject;
import net.chimera.dh.DhMod;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** The Shaders page says why Chimera draws nothing of an installed mod. */
final class ChimeraSettingsPageTest {
    @Test
    void everyRefusalOfDistantHorizonsExplainsItself() throws IOException {
        JsonObject names = PerformancePageTest.english();
        assertTrue(names.has("options.chimera.distantHorizons"));
        for (DhMod.Refusal refusal : DhMod.Refusal.values()) {
            String why = names.get("options.chimera.distantHorizons." + PerformancePage.key(refusal)).getAsString()
                    .formatted("3.9.9", DhMod.OLDEST);
            assertTrue(why.contains("3.9.9") && why.contains(DhMod.OLDEST), why);
        }
    }
}
