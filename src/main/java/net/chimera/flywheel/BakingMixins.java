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
 * Gates the optional baking, separate AO and shadow-frame hooks to the Flywheel internals they were written for, and
 * the chain conveyor hooks to Create's as well.
 */
public final class BakingMixins implements IMixinConfigPlugin {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    /** 1.0.6 and its patch releases. */
    private static final String WRITTEN_FOR = "[1.0.6,1.1)";
    /** Create 6.0.10 and its patch releases, whose chain conveyor the chain hooks were written for. */
    private static final String CHAINS_WRITTEN_FOR = "[6.0.10,6.1)";
    private boolean apply;
    private boolean chains;

    @Override
    public void onLoad(String mixinPackage) {
        ArtifactVersion version = version("flywheel");
        if (version == null) return;
        apply = within(version, WRITTEN_FOR);
        if (!apply) {
            LOGGER.warn("[chimera] Flywheel {} loaded; instanced block ids, separate AO and shadows need Flywheel {}",
                    version, WRITTEN_FOR);
        }
        ArtifactVersion create = version("create");
        chains = apply && create != null && within(create, CHAINS_WRITTEN_FOR);
        if (create != null && !chains) {
            LOGGER.info("[chimera] Create {} loaded; instanced chains need Create {}", create, CHAINS_WRITTEN_FOR);
        }
    }

    private static ArtifactVersion version(String id) {
        LoadingModList mods = LoadingModList.get();
        ModFileInfo file = mods == null ? null : mods.getModFileById(id);
        if (file == null) return null;
        return file.getMods().stream().filter(mod -> mod.getModId().equals(id)).findFirst()
                .map(IModInfo::getVersion).orElse(null);
    }

    private static boolean within(ArtifactVersion version, String range) {
        try {
            return VersionRange.createFromVersionSpec(range).containsVersion(version);
        } catch (InvalidVersionSpecificationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return mixinClassName.contains(".ChainConveyor") ? chains : apply;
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
