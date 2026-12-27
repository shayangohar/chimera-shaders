// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import net.chimera.config.ChimeraConfig;
import net.chimera.framegen.FrameGeneration;
import net.chimera.framegen.FrameGenerationMethod;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.vulkanmod.config.option.Option;

/** Keeps VulkanMod's VSync from turning on under DLSS Frame Generation, which generates nothing beside it. */
public final class VsyncLock {
    private VsyncLock() {}

    /** Whether {@code option} is VulkanMod's VSync, which has no key to go by. */
    public static boolean matches(Option<?> option) {
        return option.getName().getContents() instanceof TranslatableContents name
                && "options.vsync".equals(name.getKey());
    }

    static boolean locks() {
        return locks(ChimeraConfig.get().frameGeneration().method(), FrameGeneration.unavailable());
    }

    /** Whether the saved {@code method} is DLSS's and can run: {@code noDlss} is why it can't, or null. */
    static boolean locks(FrameGenerationMethod method, String noDlss) {
        return method == FrameGenerationMethod.DLSS && noDlss == null;
    }

    /** Greys the option out while it {@link #locks}; a VSync still on can always be turned off. */
    public static void apply(Option<?> option) {
        option.setActivationFn(() -> !locks() || Minecraft.getInstance().options.enableVsync().get());
    }
}
