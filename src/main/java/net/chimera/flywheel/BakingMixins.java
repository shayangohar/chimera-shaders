// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import java.util.List;
import java.util.Set;
import net.neoforged.fml.loading.LoadingModList;
import net.neoforged.fml.loading.moddiscovery.ModFileInfo;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Applies the hooks into Flywheel's model baking ({@link BakedBlocks}) only to the Flywheel they were written
 * against: they reach into its library's internals, which a release may change. Without them a shader pack sees no
 * block on Create's parts.
 */
public final class BakingMixins implements IMixinConfigPlugin {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    private static final String WRITTEN_FOR = "1.0.6";
    private boolean apply;

    @Override
    public void onLoad(String mixinPackage) {
        LoadingModList mods = LoadingModList.get();
        ModFileInfo file = mods == null ? null : mods.getModFileById("flywheel");
        if (file == null) return;
        String version = file.getMods().stream().filter(mod -> mod.getModId().equals("flywheel")).findFirst()
                .map(mod -> mod.getVersion().toString()).orElse("?");
        apply = version.equals(WRITTEN_FOR);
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
