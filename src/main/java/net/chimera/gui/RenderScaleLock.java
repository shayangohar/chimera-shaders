// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import net.chimera.render.ChimeraRenderer;
import net.chimera.upscale.Upscaler;
import net.minecraft.network.chat.Component;
import net.vulkanmod.config.option.Option;

import java.util.function.Function;

/**
 * Greys out VulkanMod's Render Scale while a shader pack renders, which ignores it. A greyed option shows no
 * tooltip, so the value says what sets the size.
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
                : Upscaler.running() ? Component.translatable("options.chimera.renderScale.dlss", Upscaler.name())
                : Component.translatable("options.chimera.renderScale.shaderPack"));
    }

    private static boolean packRenders() {
        return ChimeraRenderer.loadedPack() != null;
    }
}
