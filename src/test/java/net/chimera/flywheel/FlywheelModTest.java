// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import org.junit.jupiter.api.Test;

/** Instancing runs on the Flywheel Create asks for, not on an older copy another mod brings. */
final class FlywheelModTest {
    @Test
    void instancingTakesTheFlywheelCreateAsksFor() {
        assertFalse(FlywheelMod.supports(new DefaultArtifactVersion("1.0.4")), "Vanillin 1.1.3's copy");
        assertTrue(FlywheelMod.supports(new DefaultArtifactVersion("1.0.6")));
        assertTrue(FlywheelMod.supports(new DefaultArtifactVersion("1.0.7")));
        assertFalse(FlywheelMod.supports(new DefaultArtifactVersion("2.0.0")));
    }
}
