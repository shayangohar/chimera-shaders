// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Leaves Frame Generation's hooks out where it can't run: only Windows has it. Elsewhere they would do nothing but
 * clash with mods that hook the same VulkanMod calls, such as MetalFX For MC.
 */
public final class FrameGenerationMixins implements IMixinConfigPlugin {
    private static final String PREFIX = "net.chimera.mixin.ChimeraFrameGeneration";

    private final boolean windows = isWindows(System.getProperty("os.name"));

    /** As LWJGL's Platform tells it, without loading LWJGL this early. */
    static boolean isWindows(String osName) {
        return osName.startsWith("Windows");
    }

    static boolean applies(String mixinClassName, boolean windows) {
        return windows || !mixinClassName.startsWith(PREFIX);
    }

    @Override
    public void onLoad(String mixinPackage) {
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return applies(mixinClassName, windows);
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
