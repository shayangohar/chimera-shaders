// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import net.chimera.config.ChimeraConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.vulkanmod.config.option.Option;

/** Keeps VulkanMod's VSync from turning on under Frame Generation, which generates nothing beside it. */
public final class VsyncLock {
    private VsyncLock() {}

    /** Whether {@code option} is VulkanMod's VSync, which has no key to go by. */
    public static boolean matches(Option<?> option) {
        return option.getName().getContents() instanceof TranslatableContents name
                && "options.vsync".equals(name.getKey());
    }

    /** Greys the option out while Frame Generation is on; a VSync still on can always be turned off. */
    public static void apply(Option<?> option) {
        option.setActivationFn(() -> !ChimeraConfig.get().frameGeneration().enabled()
                || Minecraft.getInstance().options.enableVsync().get());
    }
}
