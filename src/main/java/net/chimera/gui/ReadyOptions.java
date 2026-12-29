// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import net.chimera.config.ChimeraConfig;
import net.chimera.framegen.FrameGeneration;
import net.chimera.framegen.FrameGenerationMethod;
import net.chimera.framegen.FrameGenerationSettings;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.vulkanmod.config.gui.OptionBlock;
import net.vulkanmod.config.option.CyclingOption;
import net.vulkanmod.config.option.Option;

/**
 * The Advanced page's row for NVIDIA's Streamline, which has to start with the game for DLSS Frame Generation and
 * Reflex to turn on in it. Everything else turns on without.
 */
final class ReadyOptions {
    private static final String KEY = "options.chimera.ready";
    private static final String FRAME_GENERATION = KEY + ".frameGeneration";

    private ReadyOptions() {}

    static OptionBlock block(ChimeraConfig config) {
        CyclingOption<FrameGenerationMethod> ready = new LockableCyclingOption<>(
                Component.translatable(FRAME_GENERATION),
                new FrameGenerationMethod[] {FrameGenerationMethod.OFF, FrameGenerationMethod.DLSS},
                config::setFrameGenerationReady, config::frameGenerationReady);
        ready.setTranslator(FrameGenerationOptions::methodName);
        ready.setTooltip(next -> tooltip(FRAME_GENERATION + "." + PerformancePage.key(next),
                next == FrameGenerationMethod.OFF ? literal(FrameGeneration.readyTurnedOff(),
                        FrameGeneration.reflexUnavailable())
                        : state(config.frameGeneration(), FrameGeneration.reflexUnavailable(),
                        FrameGeneration.unavailable(), FrameGeneration.streamlineRuns())));
        // one left on where it can't run still turns off
        ready.setActivationFn(() -> FrameGeneration.reflexUnavailable() == null
                || config.frameGenerationReady() != FrameGenerationMethod.OFF);
        return new OptionBlock(Component.translatable(KEY).getString(), new Option<?>[]{ready});
    }

    private static Component tooltip(String key, Component state) {
        MutableComponent text = Component.translatable(key + ".tooltip");
        return state == null ? text : text.append("\n\n").append(state.copy().withStyle(ChatFormatting.GOLD));
    }

    /** The first of the two there is, or null. */
    private static Component literal(String first, String second) {
        String text = first == null ? second : first;
        return text == null ? null : Component.literal(text);
    }

    /**
     * What becomes of keeping Streamline ready: {@code block} says why it can't start, and {@code generation} why Frame
     * Generation can't run, which leaves it to Reflex, each null for nothing; {@code now} where it has started.
     */
    static Component state(FrameGenerationSettings saved, String block, String generation, boolean now) {
        if (block != null) return Component.literal(block);
        // what is on comes first at the next start
        if (saved.method() == FrameGenerationMethod.FSR) return Component.translatable(KEY + ".inUse");
        MutableComponent state = Component.translatable(KEY + (now ? ".now" : ".restart"));
        return generation == null ? state
                : state.append(" ").append(Component.translatable(KEY + ".reflexOnly", generation));
    }

    /** {@code text}, which speaks of a restart for Streamline's sake, and where to spare the next one. */
    static Component restart(MutableComponent text) {
        return ChimeraConfig.get().frameGenerationReady() == FrameGenerationMethod.DLSS ? text
                : text.append(" ").append(Component.translatable(KEY + ".hint"));
    }
}
