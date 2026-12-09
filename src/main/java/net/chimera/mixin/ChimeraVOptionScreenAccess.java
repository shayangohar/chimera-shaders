// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.vulkanmod.config.gui.VOptionScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Rebuilds VulkanMod's settings pages as after Apply, keeping unapplied values as its drafts. */
@Mixin(value = VOptionScreen.class, remap = false)
public interface ChimeraVOptionScreenAccess {
    @Invoker("rebuildPagesFromCurrentOptions") void chimera$rebuildPages();
    @Invoker("updateState") void chimera$updateState();
}
