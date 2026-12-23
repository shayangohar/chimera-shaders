// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable;

import net.chimera.LoadedMods;
import org.apache.maven.artifact.versioning.ArtifactVersion;

/** Whether a Sable whose ships Chimera can draw is installed; safe to load without it, as nothing else here is. */
public final class SableMod {
    /** Its renderer's classes are internal, and one that changed would crash the game; these releases have the same. */
    static final String WRITTEN_FOR = "[2.0.6,2.0.7]";

    private SableMod() {
    }

    public static boolean supported() {
        ArtifactVersion version = LoadedMods.version("sable");
        return version != null && LoadedMods.within(version, WRITTEN_FOR);
    }
}
