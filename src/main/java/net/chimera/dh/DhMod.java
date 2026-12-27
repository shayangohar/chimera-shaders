// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import net.chimera.LoadedMods;
import org.apache.maven.artifact.versioning.ArtifactVersion;

/** Whether a Distant Horizons whose terrain Chimera can draw is installed; safe to load without it. */
public final class DhMod {
    /** The first with the compact quads {@code lod_vertex.glsl} reads. */
    public static final String OLDEST = "3.5.0";

    private DhMod() {
    }

    public static boolean supported() {
        ArtifactVersion version = LoadedMods.version("distanthorizons");
        return version != null && LoadedMods.within(version, "[" + OLDEST + ",)");
    }

    /** The version installed when that is too old, else null. */
    public static String outdated() {
        ArtifactVersion version = LoadedMods.version("distanthorizons");
        return version == null || supported() ? null : version.toString();
    }
}
