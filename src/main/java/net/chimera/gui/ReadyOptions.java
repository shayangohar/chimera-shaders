// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import net.chimera.config.ChimeraConfig;
import net.chimera.framegen.FrameGeneration;
import net.chimera.framegen.FrameGenerationMethod;
import net.chimera.framegen.FrameGenerationSettings;
import net.chimera.fsr.Fsr;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.vulkanmod.config.gui.OptionBlock;
import net.vulkanmod.config.option.CyclingOption;
import net.vulkanmod.config.option.Option;
import net.vulkanmod.config.option.SwitchOption;

/**
 * The Advanced page's rows for what every start gets ready, so that the player can turn it on in game later. Frame
 * Generation is one row, as only one vendor's part can start with the game.
 */
final class ReadyOptions {
    private static final String KEY = "options.chimera.ready";
    private static final String FRAME_GENERATION = KEY + ".frameGeneration";
    private static final String FSR4 = KEY + ".fsr4";

    private ReadyOptions() {}

    static OptionBlock block(ChimeraConfig config) {
        return new OptionBlock(Component.translatable(KEY).getString(),
                new Option<?>[]{frameGeneration(config), fsr4(config)});
    }

    private static Option<FrameGenerationMethod> frameGeneration(ChimeraConfig config) {
        FrameGenerationMethod[] choices = FrameGenerationOptions.choices(config.frameGenerationReady(),
                FrameGeneration::startBlock, false);
        CyclingOption<FrameGenerationMethod> ready = new LockableCyclingOption<>(
                Component.translatable(FRAME_GENERATION), choices, config::setFrameGenerationReady,
                config::frameGenerationReady);
        ready.setTranslator(FrameGenerationOptions::methodName);
        ready.setTooltip(next -> tooltip(FRAME_GENERATION + "." + PerformancePage.key(next),
                frameGenerationState(next, config.frameGeneration())));
        ready.setActivationFn(() -> choices.length > 1);
        return ready;
    }

    private static Option<Boolean> fsr4(ChimeraConfig config) {
        SwitchOption ready = new LockableSwitchOption(Component.translatable(FSR4), config::setFsr4Ready,
                config::fsr4Ready);
        ready.setTooltip(on -> tooltip(FSR4, fsr4State(on)));
        // one left on where it can't run still turns off
        ready.setActivationFn(() -> Fsr.fsr4StartBlock() == null || config.fsr4Ready());
        return ready;
    }

    private static Component tooltip(String key, Component state) {
        MutableComponent text = Component.translatable(key + ".tooltip");
        return state == null ? text : text.append("\n\n").append(state.copy().withStyle(ChatFormatting.GOLD));
    }

    /** For Off, that a crash turned it off or why neither is on offer; else whether it can start, and has. */
    private static Component frameGenerationState(FrameGenerationMethod ready, FrameGenerationSettings saved) {
        if (ready == FrameGenerationMethod.OFF) {
            String turnedOff = FrameGeneration.readyTurnedOff();
            return turnedOff == null ? FrameGenerationOptions.reasons(FrameGeneration::startBlock)
                    : Component.literal(turnedOff);
        }
        return frameGenerationState(ready, saved, FrameGeneration.startBlock(ready),
                FrameGeneration.unavailable(ready), !FrameGeneration.needsRestart(ready));
    }

    /**
     * What becomes of {@code ready}: {@code block} says why it can't start, and {@code generation} why its Frame
     * Generation can't run, which leaves NVIDIA's to Reflex, each null for nothing; {@code now} where it has started.
     */
    static Component frameGenerationState(FrameGenerationMethod ready, FrameGenerationSettings saved, String block,
            String generation, boolean now) {
        if (block != null) return Component.literal(block);
        // what is on comes first at the next start
        if (saved.starts(ready) != ready) {
            return Component.translatable(KEY + ".inUse." + (saved.enabled() ? PerformancePage.key(saved.method())
                    : "reflex"));
        }
        MutableComponent state = readiness(now);
        return generation == null ? state
                : state.append(" ").append(Component.translatable(KEY + ".reflexOnly", generation));
    }

    private static Component fsr4State(boolean on) {
        String reason = Fsr.fsr4StartBlock();
        if (reason == null && !on) reason = Fsr.readyTurnedOff();
        if (reason != null) return Component.literal(reason);
        return on ? readiness(Fsr.deviceHasFsr4()) : null;
    }

    private static MutableComponent readiness(boolean now) {
        return Component.translatable(KEY + (now ? ".now" : ".restart"));
    }

    /** {@code text}, which speaks of a restart, and where to spare the next one unless it is {@code kept} ready. */
    static Component restart(MutableComponent text, boolean kept) {
        return kept ? text : text.append(" ").append(Component.translatable(KEY + ".hint"));
    }
}
