// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import com.google.gson.JsonObject;
import net.chimera.dh.DhMod;
import net.chimera.sable.SableMod;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
            assertTrue(why.contains(refusal == DhMod.Refusal.OUTDATED ? "You have 3.9.9" : "Horizons 3.9.9"), why);
            // no other version would do better with that driver
            assertEquals(refusal != DhMod.Refusal.DRIVER, why.contains(DhMod.OLDEST), why);
        }
    }

    @Test
    void anotherSableIsToldWhichWork() throws IOException {
        JsonObject names = PerformancePageTest.english();
        assertTrue(names.has("options.chimera.sable"));
        String why = names.get("options.chimera.sable.version").getAsString()
                .formatted(SableMod.OLDEST, SableMod.NEWEST, "2.0.8");
        assertTrue(why.contains(SableMod.OLDEST + " to " + SableMod.NEWEST) && why.contains("2.0.8"), why);
    }
}
