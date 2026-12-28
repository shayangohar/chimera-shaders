// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable;

import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class SableModTest {
    /** The settings page names the two ends of the range. */
    @Test
    void onlyTheReleasesWrittenForAreDrawn() {
        for (String version : new String[] {SableMod.OLDEST, SableMod.NEWEST}) {
            assertTrue(SableMod.writtenFor(new DefaultArtifactVersion(version)), version);
        }
        for (String version : new String[] {"2.0.5", "2.0.8", "2.1.0"}) {
            assertFalse(SableMod.writtenFor(new DefaultArtifactVersion(version)), version);
        }
    }
}
