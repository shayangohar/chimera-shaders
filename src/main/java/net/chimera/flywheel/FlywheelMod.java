// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import net.chimera.ChimeraMod;
import net.chimera.LoadedMods;
import net.neoforged.fml.ModList;
import org.apache.maven.artifact.versioning.ArtifactVersion;
import org.apache.maven.artifact.versioning.InvalidVersionSpecificationException;
import org.apache.maven.artifact.versioning.VersionRange;

/**
 * Whether a Flywheel the backend works with is loaded, Chimera's own copy or another mod's; the one class of this
 * package safe to load without it.
 */
public final class FlywheelMod {
    /**
     * The Flywheel API the backend is built against, and what Create 6.0.10 asks for. Another mod's bundled copy can
     * win over Create's: Vanillin 1.1.3 brings 1.0.4.
     */
    private static final String SUPPORTED = "[1.0.6,2.0)";
    private static Boolean installed;

    private FlywheelMod() {
    }

    public static synchronized boolean installed() {
        if (installed == null) installed = check();
        return installed;
    }

    /**
     * Whether Create is there to draw its parts through Flywheel, which every Chimera brings; safe to ask at the
     * first pack load, while mods still load.
     */
    public static boolean drawsCreate() {
        ArtifactVersion version = LoadedMods.version("flywheel");
        return version != null && supports(version) && LoadedMods.version("create") != null;
    }

    private static boolean check() {
        ModList mods = ModList.get();
        if (mods == null || !mods.isLoaded("flywheel")) return false;
        ArtifactVersion version = mods.getModContainerById("flywheel").orElseThrow().getModInfo().getVersion();
        if (supports(version)) return true;
        ChimeraMod.LOGGER.warn("[chimera] Flywheel {} is loaded; instancing needs {}, so nothing is instanced",
                version, SUPPORTED);
        return false;
    }

    static boolean supports(ArtifactVersion version) {
        try {
            return VersionRange.createFromVersionSpec(SUPPORTED).containsVersion(version);
        } catch (InvalidVersionSpecificationException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
