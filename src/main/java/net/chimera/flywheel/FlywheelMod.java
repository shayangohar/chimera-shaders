// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import net.chimera.ChimeraMod;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.LoadingModList;
import org.apache.maven.artifact.versioning.ArtifactVersion;
import org.apache.maven.artifact.versioning.InvalidVersionSpecificationException;
import org.apache.maven.artifact.versioning.VersionRange;

/** Whether a Flywheel the backend works with is installed; the one class of this package safe to load without it. */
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

    /** Whether some Flywheel is loading; unlike {@link #installed}, safe to ask at the first pack load. */
    public static boolean loading() {
        LoadingModList mods = LoadingModList.get();
        return mods != null && mods.getModFileById("flywheel") != null;
    }

    /** Whether a Flywheel the backend works with is loading; like {@link #loading}, safe at the first pack load. */
    public static boolean supportedLoading() {
        LoadingModList mods = LoadingModList.get();
        return mods != null && mods.getMods().stream()
                .anyMatch(mod -> mod.getModId().equals("flywheel") && supports(mod.getVersion()));
    }

    private static boolean check() {
        ModList mods = ModList.get();
        if (mods == null || !mods.isLoaded("flywheel")) return false;
        ArtifactVersion version = mods.getModContainerById("flywheel").orElseThrow().getModInfo().getVersion();
        if (supports(version)) return true;
        ChimeraMod.LOGGER.warn("[chimera] Flywheel {} is loaded; instancing needs {}, so Create draws without it",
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
