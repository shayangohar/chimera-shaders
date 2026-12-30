// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import net.chimera.config.ChimeraConfig;
import net.chimera.framegen.FrameGeneration;
import net.chimera.framegen.FrameGenerationMethod;
import net.chimera.framegen.FrameGenerationSettings;
import net.chimera.framegen.StreamlineStart;
import net.chimera.framegen.StreamlineUse;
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
        CyclingOption<StreamlineStart> ready = new LockableCyclingOption<>(Component.translatable(FRAME_GENERATION),
                StreamlineStart.values(), config::setStreamlineStart, config::streamlineStart);
        ready.setTranslator(next -> Component.translatable(FRAME_GENERATION + "." + PerformancePage.key(next)));
        ready.setTooltip(next -> tooltip(FRAME_GENERATION + "." + PerformancePage.key(next), state(next,
                config.frameGeneration(), config.streamlineUse(), now())));
        // one left on where it can't run still turns off
        ready.setActivationFn(() -> FrameGeneration.reflexUnavailable() == null
                || config.streamlineStart() == StreamlineStart.ON);
        return new OptionBlock(Component.translatable(KEY).getString(), new Option<?>[]{ready});
    }

    /**
     * How Streamline stands in this game: why it can't start, why Frame Generation can't run, which leaves it to
     * Reflex, and that a crash turned it off, each null for nothing; {@code runs} where it has started.
     */
    record Now(String block, String generation, String turnedOff, boolean runs) {}

    static Now now() {
        // Reflex asks for less than Frame Generation, so only what stops it makes Streamline useless
        return new Now(FrameGeneration.reflexUnavailable(), FrameGeneration.unavailable(),
                FrameGeneration.readyTurnedOff(), FrameGeneration.streamlineRuns());
    }

    private static Component tooltip(String key, Component state) {
        MutableComponent text = Component.translatable(key + ".tooltip");
        return state == null ? text : text.append("\n\n").append(state.copy().withStyle(ChatFormatting.GOLD));
    }

    /** What becomes of {@code ready}; null where the tooltip has said it all. */
    static Component state(StreamlineStart ready, FrameGenerationSettings saved, StreamlineUse use, Now now) {
        if (now.block() != null) return Component.literal(now.block());
        // what is on comes first at the next start
        if (ready != StreamlineStart.OFF && saved.method() == FrameGenerationMethod.FSR) {
            return Component.translatable(KEY + ".inUse");
        }
        boolean starts = ready != StreamlineStart.OFF && use.starts(saved, ready);
        if (now.turnedOff() != null && !starts) return Component.literal(now.turnedOff());
        if (ready == StreamlineStart.OFF) return null;
        if (!now.runs()) return Component.translatable(KEY + (starts ? ".restart" : ".unused"));
        MutableComponent state = Component.translatable(KEY + ".now");
        return now.generation() == null ? state
                : state.append(" ").append(Component.translatable(KEY + ".reflexOnly", now.generation()));
    }

    /** {@code text}, which speaks of a restart for Streamline's sake, and how to spare the next where Auto won't. */
    static Component restart(MutableComponent text) {
        return ChimeraConfig.get().streamlineStart() != StreamlineStart.OFF ? text
                : text.append(" ").append(Component.translatable(KEY + ".hint"));
    }
}
