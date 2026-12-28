// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable;

import net.chimera.LoadedMods;
import org.apache.maven.artifact.versioning.ArtifactVersion;

/** Whether a Sable whose ships Chimera can draw is installed; safe to load without it, as nothing else here is. */
public final class SableMod {
    /** Its renderer's classes are internal, and one that changed would crash the game; these releases have the same. */
    public static final String OLDEST = "2.0.6";
    public static final String NEWEST = "2.0.7";

    private SableMod() {
    }

    public static boolean supported() {
        ArtifactVersion version = LoadedMods.version("sable");
        return version != null && writtenFor(version);
    }

    static boolean writtenFor(ArtifactVersion version) {
        return LoadedMods.within(version, "[" + OLDEST + "," + NEWEST + "]");
    }

    /** The version installed when it draws its ships itself, as Chimera can't, else null. */
    public static String unsupported() {
        ArtifactVersion version = LoadedMods.version("sable");
        return version == null || writtenFor(version) ? null : version.toString();
    }
}
