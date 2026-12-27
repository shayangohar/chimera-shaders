// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import net.chimera.ChimeraMod;
import net.chimera.LoadedMods;
import org.apache.maven.artifact.versioning.ArtifactVersion;

/** Whether a Distant Horizons whose terrain Chimera can draw is installed; safe to load without it. */
public final class DhMod {
    /** The first with the compact quads {@code lod_vertex.glsl} reads. */
    public static final String OLDEST = "3.5.0";

    private static volatile boolean running;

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

    /** Has Chimera draw the terrain of a supported version, or says why it doesn't. */
    public static void start() {
        // a method reference would load the class out here
        if (supported()) start(() -> DistantHorizons.register());
        if (outdated() == null) return;
        ChimeraMod.LOGGER.warn("[chimera] Distant Horizons {} loaded; its terrain needs {} or newer", outdated(),
                OLDEST);
    }

    /** A later version may lack a class that Chimera's use, which must not stop the game from starting. */
    static void start(Runnable register) {
        try {
            register.run();
            running = true;
        } catch (RuntimeException | LinkageError failure) {
            ChimeraMod.LOGGER.error("[chimera] Distant Horizons {} is not one Chimera can draw the terrain of: {}",
                    LoadedMods.version("distanthorizons"), failure.toString());
        }
    }

    /** Whether {@link DistantHorizons} works; without that, not even its class may load. */
    public static boolean running() {
        return running;
    }
}
