// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import net.chimera.render.PackLodInputs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class DhModTest {
    /** What the JVM throws where an event or a method of the API has gone. */
    @Test
    void aVersionWithoutWhatIsNeededIsLeftAlone() {
        PackLodInputs.follow(null);
        DhMod.start(() -> {
            throw new NoClassDefFoundError("com/seibel/distanthorizons/api/methods/events/Gone");
        });
        assertFalse(DhMod.running());
        assertEquals(DhMod.Refusal.INCOMPLETE, DhMod.refusal(), "which the settings page says");
        assertFalse(PackLodInputs.followed(), "a pack that loaded for it loads again");
        DhMod.start(() -> { });
        assertTrue(DhMod.running());
    }

    /** Laid out as Distant Horizons writes it. */
    private static boolean switchedOn(Path folder, String mode) throws IOException {
        return DhMod.switchedOn(Files.writeString(folder.resolve("DistantHorizons.toml"), """
                _version = 6

                [client]
                    [client.advanced]
                        [client.advanced.debugging]
                            # DISABLED: Disable rendering
                            rendererMode = "%s"
                """.formatted(mode)));
    }

    /** The first pack loads before Distant Horizons has started, and most often need not load again. */
    @Test
    void itsConfigFileSaysWhetherItWillDraw(@TempDir Path folder) throws IOException {
        assertTrue(DhMod.switchedOn(folder.resolve("DistantHorizons.toml")), "its first start");
        assertTrue(switchedOn(folder, "DEFAULT"));
        assertFalse(switchedOn(folder, "DISABLED"));
        assertFalse(switchedOn(folder, "DEBUG_TRIANGLE"), "as its API has it");
        assertTrue(DhMod.switchedOn(Files.writeString(folder.resolve("empty.toml"), "")));
        assertTrue(DhMod.switchedOn(Files.writeString(folder.resolve("broken.toml"), "[client")));
    }
}
