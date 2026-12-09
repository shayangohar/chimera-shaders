// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import net.chimera.dlss.Dlss;
import net.chimera.render.ChimeraRenderer;
import net.minecraft.network.chat.Component;
import net.vulkanmod.config.option.Option;

import java.util.function.Function;

/**
 * Greys out VulkanMod's Render Scale while a shader pack renders: Chimera draws packs at full size, or at DLSS's
 * render size, and VulkanMod's scaled pass is not in use, as NVIDIA's guidelines ask of a scale beside DLSS. A
 * greyed option shows no tooltip, so its value says who sets the size.
 */
public final class RenderScaleLock {
    private RenderScaleLock() {}

    @SuppressWarnings("unchecked")
    public static void apply(Option<?> option) {
        Option<Object> scale = (Option<Object>) option;
        Function<Object, Component> own = scale.getTranslator();
        scale.setActivationFn(() -> !packRenders());
        scale.setTranslator(value -> !packRenders()
                ? own != null ? own.apply(value) : Component.literal(String.valueOf(value))
                : Component.translatable(Dlss.running() ? "options.chimera.renderScale.dlss"
                        : "options.chimera.renderScale.shaderPack"));
    }

    private static boolean packRenders() {
        return ChimeraRenderer.loadedPack() != null;
    }
}
