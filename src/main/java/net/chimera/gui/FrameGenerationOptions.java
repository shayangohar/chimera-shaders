// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import net.chimera.config.ChimeraConfig;
import net.chimera.framegen.FrameGeneration;
import net.chimera.framegen.FrameGenerationSettings;
import net.chimera.framegen.ReflexMode;
import net.chimera.framegen.StreamlineDownload;
import net.chimera.render.ChimeraRenderer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.vulkanmod.config.gui.OptionBlock;
import net.vulkanmod.config.option.CyclingOption;
import net.vulkanmod.config.option.Option;

import java.util.stream.IntStream;

/** The Performance page's Frame Generation and Reflex rows. */
final class FrameGenerationOptions {
    /** Frame Generation's draft, which Reflex's row follows. */
    private static final PerformancePage.Draft<Boolean> GENERATING = new PerformancePage.Draft<>();

    private FrameGenerationOptions() {}

    /** The multiplier goes as far as the GPU has said it generates, which it says once Frame Generation has run. */
    static OptionBlock block(ChimeraConfig config) {
        String reason = FrameGeneration.unavailable();
        int most = most(FrameGeneration.maxMultiplierKnown(), FrameGeneration.maxMultiplier(),
                config.frameGenerationMost(), config.frameGeneration());
        Integer[] choices = IntStream.concat(IntStream.of(0),
                IntStream.rangeClosed(FrameGenerationSettings.MIN_MULTIPLIER, most)).boxed().toArray(Integer[]::new);
        CyclingOption<Integer> frames = new LockableCyclingOption<>(
                Component.translatable("options.chimera.frameGeneration"), choices,
                multiplier -> setFrames(config, multiplier), () -> frames(config.frameGeneration(), most));
        frames.setTranslator(FrameGenerationOptions::framesText);
        frames.setTooltip(next -> framesTooltip(next, reason));
        // a setting left on where Frame Generation can't run still turns off
        frames.setActivationFn(() -> reason == null || config.frameGeneration().enabled());
        frames.setOnChange(() -> GENERATING.set(frames.getNewValue() != 0, config.frameGeneration().enabled()));
        String title = Component.translatable("options.chimera.frameGeneration").getString();
        if (StreamlineDownload.offered()) {
            return new OptionBlock(title, new Option<?>[]{frames,
                    new LibraryOption(LibraryOption.Source.FRAME_GENERATION)});
        }
        return new OptionBlock(title, new Option<?>[]{frames, reflexOption(config, generating())});
    }

    /** Reflex's mode, a setting of its own; beside Frame Generation, which holds it on, Off isn't offered. */
    private static CyclingOption<ReflexMode> reflexOption(ChimeraConfig config, boolean generating) {
        String reason = FrameGeneration.reflexUnavailable();
        ReflexMode[] choices = generating ? new ReflexMode[]{ReflexMode.ON, ReflexMode.BOOST} : ReflexMode.values();
        CyclingOption<ReflexMode> reflex = new LockableCyclingOption<>(
                Component.translatable("options.chimera.reflex"), choices, config::setReflex,
                () -> reflex(config.frameGeneration().reflex(), generating));
        reflex.setTranslator(next -> Component.translatable("options.chimera.reflex." + PerformancePage.key(next)));
        reflex.setTooltip(next -> reflexTooltip(next, reason, generating));
        // a mode left on where Reflex can't run still turns off
        reflex.setActivationFn(() -> reason == null
                || !generating && config.frameGeneration().reflex() != ReflexMode.OFF);
        return reflex;
    }

    /** Reflex's mode as the page shows it: the saved one, and on at least beside Frame Generation. */
    static ReflexMode reflex(ReflexMode saved, boolean generating) {
        return generating && saved == ReflexMode.OFF ? ReflexMode.ON : saved;
    }

    private static Component reflexTooltip(ReflexMode mode, String reason, boolean generating) {
        MutableComponent text = Component.translatable("options.chimera.reflex.tooltip");
        Component state = reflexState(mode, reason, generating);
        if (state != null) text.append("\n\n").append(state.copy().withStyle(ChatFormatting.GOLD));
        return text;
    }

    private static Component reflexState(ReflexMode mode, String reason, boolean generating) {
        if (reason != null) return Component.literal(reason);
        if (mode == ReflexMode.OFF) {
            String turnedOff = FrameGeneration.turnedOff();
            return turnedOff == null ? null : Component.literal(turnedOff);
        }
        if (!FrameGeneration.active()) return Component.translatable("options.chimera.reflex.restart");
        return generating ? Component.translatable("options.chimera.reflex.held") : null;
    }

    /** The most frames on offer: the GPU's count, else the larger of its remembered count and the saved multiplier. */
    static int most(boolean known, int reported, int remembered, FrameGenerationSettings saved) {
        return known ? reported : Math.max(remembered, saved.multiplier());
    }

    /** The saved multiplier as the page shows it: what is saved, running or not, and no more than the most. */
    static int frames(FrameGenerationSettings saved, int most) {
        return saved.enabled() ? Math.min(saved.multiplier(), most) : 0;
    }

    private static void setFrames(ChimeraConfig config, int multiplier) {
        config.setFrameGeneration(multiplier != 0);
        if (multiplier != 0) config.setFrameGenerationMultiplier(multiplier);
    }

    private static Component framesText(int multiplier) {
        return multiplier == 0 ? Component.translatable("options.off") : Component.literal(multiplier + "x");
    }

    /** Says why Frame Generation can't run, or what stands between the setting and generated frames. */
    private static Component framesTooltip(int multiplier, String reason) {
        MutableComponent text = Component.translatable("options.chimera.frameGeneration.tooltip");
        Component state = framesState(multiplier, reason);
        if (state != null) text.append("\n\n").append(state.copy().withStyle(ChatFormatting.GOLD));
        return text;
    }

    private static Component framesState(int multiplier, String reason) {
        if (reason != null) return Component.literal(reason);
        if (multiplier == 0) {
            String turnedOff = FrameGeneration.turnedOff();
            return turnedOff == null ? null : Component.literal(turnedOff);
        }
        if (!FrameGeneration.active()) {
            // a GPU that has never said what it makes says so once Streamline starts
            boolean unknown = ChimeraConfig.get().frameGenerationMost() <= FrameGenerationSettings.MIN_MULTIPLIER;
            return Component.translatable("options.chimera.frameGeneration.restart" + (unknown ? ".more" : ""));
        }
        if (Minecraft.getInstance().options.enableVsync().get()) {
            return Component.translatable("options.chimera.frameGeneration.vsync");
        }
        if (ChimeraRenderer.loadedPack() == null) return Component.translatable("options.chimera.frameGeneration.pack");
        if (ChimeraRenderer.packLacksHand()) return Component.translatable("options.chimera.frameGeneration.hand");
        return null;
    }

    /** Forgets the draft once it's applied. */
    static void applied() {
        GENERATING.clear();
    }

    /** Whether Frame Generation can run and is on, as picked on this screen before Apply, else as saved. */
    static boolean generating() {
        return FrameGeneration.unavailable() == null
                && GENERATING.get(ChimeraConfig.get().frameGeneration().enabled());
    }
}
