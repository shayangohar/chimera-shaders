// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import java.util.List;
import java.util.Set;
import net.neoforged.fml.loading.LoadingModList;
import net.neoforged.fml.loading.moddiscovery.ModFileInfo;
import net.neoforged.neoforgespi.language.IModInfo;
import org.apache.maven.artifact.versioning.ArtifactVersion;
import org.apache.maven.artifact.versioning.InvalidVersionSpecificationException;
import org.apache.maven.artifact.versioning.VersionRange;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Applies the hooks into Flywheel's model baking ({@link BakedBlocks}) only to the Flywheel releases whose library
 * internals they were written against. The config is not required: a hook that no longer fits is left out, and a
 * shader pack then sees no block on Create's parts.
 */
public final class BakingMixins implements IMixinConfigPlugin {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    /** 1.0.6, and its patch releases, whose baking keeps the same calls. */
    private static final String WRITTEN_FOR = "[1.0.6,1.1)";
    private boolean apply;

    @Override
    public void onLoad(String mixinPackage) {
        LoadingModList mods = LoadingModList.get();
        ModFileInfo file = mods == null ? null : mods.getModFileById("flywheel");
        if (file == null) return;
        ArtifactVersion version = file.getMods().stream().filter(mod -> mod.getModId().equals("flywheel"))
                .findFirst().map(IModInfo::getVersion).orElse(null);
        try {
            apply = version != null && VersionRange.createFromVersionSpec(WRITTEN_FOR).containsVersion(version);
        } catch (InvalidVersionSpecificationException failure) {
            throw new IllegalStateException(failure);
        }
        if (!apply) {
            LOGGER.warn("[chimera] Flywheel {} is loaded; shader packs see the blocks of Create's parts with "
                    + "Flywheel {} only", version, WRITTEN_FOR);
        }
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return apply;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo info) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo info) {
    }
}
