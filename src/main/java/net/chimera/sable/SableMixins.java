// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable;

import java.util.List;
import java.util.Set;
import net.chimera.LoadedMods;
import org.apache.maven.artifact.versioning.ArtifactVersion;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/** Applies the ship hooks only beside the Sable they were written for. */
public final class SableMixins implements IMixinConfigPlugin {
    @Override
    public void onLoad(String mixinPackage) {
        ArtifactVersion version = LoadedMods.version("sable");
        if (version != null && !SableMod.supported()) {
            LoggerFactory.getLogger("chimera").warn("[chimera] Sable {} loaded; drawing ships with shader packs needs "
                    + "Sable {}", version, SableMod.WRITTEN_FOR);
        }
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return SableMod.supported()
                && (!mixinClassName.endsWith(".PartLightMixin") || LoadedMods.version("flywheel") != null);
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
