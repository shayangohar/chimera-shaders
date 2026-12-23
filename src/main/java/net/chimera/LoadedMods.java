// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera;

import net.neoforged.fml.loading.LoadingModList;
import net.neoforged.fml.loading.moddiscovery.ModFileInfo;
import net.neoforged.neoforgespi.language.IModInfo;
import org.apache.maven.artifact.versioning.ArtifactVersion;
import org.apache.maven.artifact.versioning.InvalidVersionSpecificationException;
import org.apache.maven.artifact.versioning.VersionRange;

/** The versions of other mods, known before any of them is constructed. */
public final class LoadedMods {
    private LoadedMods() {
    }

    /** Null when the mod is not installed. */
    public static ArtifactVersion version(String id) {
        LoadingModList mods = LoadingModList.get();
        ModFileInfo file = mods == null ? null : mods.getModFileById(id);
        if (file == null) return null;
        return file.getMods().stream().filter(mod -> mod.getModId().equals(id)).findFirst()
                .map(IModInfo::getVersion).orElse(null);
    }

    /** Whether {@code version} lies in the Maven {@code range}. */
    public static boolean within(ArtifactVersion version, String range) {
        try {
            return VersionRange.createFromVersionSpec(range).containsVersion(version);
        } catch (InvalidVersionSpecificationException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
