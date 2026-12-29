// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import net.chimera.config.ChimeraConfig;
import net.chimera.framegen.FrameGeneration;
import net.chimera.framegen.FrameGenerationMethod;
import net.chimera.framegen.FrameGenerationSettings;
import net.chimera.framegen.ReflexMode;
import net.chimera.framegen.StreamlineDownload;
import net.chimera.fsr.Fsr;
import net.chimera.fsr.FsrVersion;
import net.chimera.render.ChimeraRenderer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.vulkanmod.config.gui.OptionBlock;
import net.vulkanmod.config.option.CyclingOption;
import net.vulkanmod.config.option.Option;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import java.util.stream.IntStream;

/** The Performance page's Frame Generation rows: whose it is, that method's own settings, and Reflex. */
final class FrameGenerationOptions {
    private static final String KEY = "options.chimera.frameGeneration";
    /** The method's draft, which the rows below it follow. */
    private static final PerformancePage.Draft<FrameGenerationMethod> METHOD = new PerformancePage.Draft<>();

    private FrameGenerationOptions() {}

    static OptionBlock block(ChimeraConfig config) {
        FrameGenerationMethod shown = shown();
        List<Option<?>> rows = new ArrayList<>(List.of(methodOption(config)));
        if (shown == FrameGenerationMethod.FSR) {
            rows.add(FrameGeneration.needsFsrLibraries() ? new LibraryOption(LibraryOption.Source.FSR_FRAME_GENERATION)
                    : versionOption(config));
        }
        int most = most(FrameGeneration.maxMultiplierKnown(), FrameGeneration.maxMultiplier(),
                config.frameGenerationMost(), config.frameGeneration());
        // a GPU that makes one frame leaves nothing to pick
        if (shown == FrameGenerationMethod.DLSS && most > FrameGenerationSettings.MIN_MULTIPLIER) {
            rows.add(multiplierOption(config, most));
        }
        rows.add(shown != FrameGenerationMethod.FSR && StreamlineDownload.offered()
                ? new LibraryOption(LibraryOption.Source.FRAME_GENERATION) : reflexOption(config, shown));
        return new OptionBlock(Component.translatable(KEY).getString(), rows.toArray(Option<?>[]::new));
    }

    private static CyclingOption<FrameGenerationMethod> methodOption(ChimeraConfig config) {
        FrameGenerationMethod[] choices = choices(config.frameGeneration().method(), FrameGeneration::unavailable,
                FrameGeneration.needsFsrLibraries());
        CyclingOption<FrameGenerationMethod> method = new LockableCyclingOption<>(Component.translatable(KEY),
                choices, config::setFrameGeneration, () -> config.frameGeneration().method());
        method.setTranslator(FrameGenerationOptions::methodName);
        method.setTooltip(FrameGenerationOptions::methodTooltip);
        method.setActivationFn(() -> choices.length > 1);
        method.setOnChange(() -> METHOD.set(method.getNewValue(), config.frameGeneration().method()));
        return method;
    }

    static Component methodName(FrameGenerationMethod method) {
        return Component.translatable(KEY + "." + PerformancePage.key(method));
    }

    /**
     * The methods on offer: those {@code block} says nothing against, AMD's where it lacks only its libraries, which
     * the row below it downloads, and the {@code saved} one, which still turns off where it can't run.
     */
    static FrameGenerationMethod[] choices(FrameGenerationMethod saved, Function<FrameGenerationMethod, String> block,
            boolean fsrLibrariesMissing) {
        return Arrays.stream(FrameGenerationMethod.values()).filter(next -> next == saved || block.apply(next) == null
                || next == FrameGenerationMethod.FSR && fsrLibrariesMissing).toArray(FrameGenerationMethod[]::new);
    }

    /** DLSS's frames shown for each drawn one, as far as the GPU has said it goes, which it says once it has run. */
    private static CyclingOption<Integer> multiplierOption(ChimeraConfig config, int most) {
        Integer[] choices = IntStream.rangeClosed(FrameGenerationSettings.MIN_MULTIPLIER, most).boxed()
                .toArray(Integer[]::new);
        CyclingOption<Integer> frames = new CyclingOption<>(Component.translatable(KEY + ".multiplier"), choices,
                config::setFrameGenerationMultiplier, () -> frames(config.frameGeneration(), most));
        frames.setTranslator(multiplier -> Component.literal(multiplier + "x"));
        frames.setTooltip(Component.translatable(KEY + ".multiplier.tooltip"));
        return frames;
    }

    private static CyclingOption<FsrVersion> versionOption(ChimeraConfig config) {
        CyclingOption<FsrVersion> version = new CyclingOption<>(Component.translatable("options.chimera.fsr.version"),
                FsrVersion.values(), config::setFrameGenerationFsrVersion,
                () -> config.frameGeneration().fsrVersion());
        version.setTranslator(FrameGenerationOptions::versionName);
        version.setTooltip(FrameGenerationOptions::versionTooltip);
        return version;
    }

    /** AMD numbers its FSR 4 generator 4.0 and its upscaler 4.1, so they don't share that name. */
    private static Component versionName(FsrVersion version) {
        return Component.translatable((version == FsrVersion.FSR4 ? KEY : "options.chimera.fsr") + ".version."
                + PerformancePage.key(version));
    }

    private static Component versionTooltip(FsrVersion version) {
        MutableComponent text = Component.translatable(KEY + ".version." + PerformancePage.key(version) + ".tooltip");
        String reason = switch (version) {
            case AUTO -> Fsr.autoLacks(FrameGeneration.fsr4Unavailable());
            case FSR4 -> FrameGeneration.fsr4Unavailable();
            case FSR3 -> null;
        };
        if (reason == null) return text;
        MutableComponent state = Component.translatable("options.chimera.fsr.version.fsr4.unavailable", reason);
        if (Fsr.fsr4Refused()) {
            state.append(" ").append(PerformancePage.retry(
                    ChimeraConfig.get().frameGeneration().fsrVersion() == version));
        }
        return text.append("\n\n").append(state.withStyle(ChatFormatting.GOLD));
    }

    /**
     * Reflex's mode, a setting of its own. DLSS Frame Generation holds it on, so Off isn't offered beside it; under
     * AMD's it waits greyed out, with the saved mode kept.
     */
    private static CyclingOption<ReflexMode> reflexOption(ChimeraConfig config, FrameGenerationMethod shown) {
        boolean waits = shown == FrameGenerationMethod.FSR;
        boolean held = shown == FrameGenerationMethod.DLSS && generating();
        String reason = FrameGeneration.reflexUnavailable();
        ReflexMode[] choices = held ? new ReflexMode[]{ReflexMode.ON, ReflexMode.BOOST} : ReflexMode.values();
        CyclingOption<ReflexMode> reflex = new LockableCyclingOption<>(
                Component.translatable("options.chimera.reflex"), choices, config::setReflex,
                () -> reflex(config.frameGeneration().reflex(), held));
        reflex.setTranslator(next -> Component.translatable("options.chimera.reflex." + PerformancePage.key(next)));
        reflex.setTooltip(next -> reflexTooltip(waits ? Component.translatable("options.chimera.reflex.waits")
                : reflexState(next, reason, held)));
        // a mode left on where Reflex can't run still turns off
        reflex.setActivationFn(() -> !waits && (reason == null
                || !held && config.frameGeneration().reflex() != ReflexMode.OFF));
        return reflex;
    }

    /** Reflex's mode as the page shows it: the saved one, and on at least beside Frame Generation. */
    static ReflexMode reflex(ReflexMode saved, boolean generating) {
        return generating && saved == ReflexMode.OFF ? ReflexMode.ON : saved;
    }

    private static Component reflexTooltip(Component state) {
        MutableComponent text = Component.translatable("options.chimera.reflex.tooltip");
        if (state != null) text.append("\n\n").append(state.copy().withStyle(ChatFormatting.GOLD));
        return text;
    }

    private static Component reflexState(ReflexMode mode, String reason, boolean generating) {
        if (reason != null) return Component.literal(reason);
        if (mode == ReflexMode.OFF) {
            String turnedOff = FrameGeneration.reflexTurnedOff();
            return turnedOff == null ? null : Component.literal(turnedOff);
        }
        if (!FrameGeneration.streamlineRuns()) {
            return ReadyOptions.restart(Component.translatable("options.chimera.reflex.restart"));
        }
        return generating ? Component.translatable("options.chimera.reflex.held") : null;
    }

    /** The most frames on offer: the GPU's count, else the larger of its remembered count and the saved multiplier. */
    static int most(boolean known, int reported, int remembered, FrameGenerationSettings saved) {
        return known ? reported : Math.max(remembered, saved.multiplier());
    }

    /** The saved multiplier as the page shows it: no more than the most. */
    static int frames(FrameGenerationSettings saved, int most) {
        return Math.min(saved.multiplier(), most);
    }

    /** Says why the method can't run, or what stands between the setting and generated frames. */
    private static Component methodTooltip(FrameGenerationMethod method) {
        MutableComponent text = Component.translatable(KEY + "." + PerformancePage.key(method) + ".tooltip");
        Component state = methodState(method);
        if (state != null) text.append("\n\n").append(state.copy().withStyle(ChatFormatting.GOLD));
        return text;
    }

    private static Component methodState(FrameGenerationMethod method) {
        if (method == FrameGenerationMethod.OFF) return offState();
        String reason = FrameGeneration.unavailable(method);
        if (reason != null) return Component.literal(reason);
        boolean dlss = method == FrameGenerationMethod.DLSS;
        String refused = FrameGeneration.refused(method);
        if (refused != null) {
            return Component.literal(refused + " ").append(PerformancePage.retry(
                    ChimeraConfig.get().frameGeneration().method() == method));
        }
        if (FrameGeneration.needsRestart(method)) {
            // a GPU that has never said what it makes says so once Streamline starts
            boolean unknown = dlss && ChimeraConfig.get().frameGenerationMost()
                    <= FrameGenerationSettings.MIN_MULTIPLIER;
            MutableComponent restart = Component.translatable(KEY + ".restart" + (unknown ? ".more" : ""));
            return dlss ? ReadyOptions.restart(restart) : restart;
        }
        if (dlss && Minecraft.getInstance().options.enableVsync().get()) {
            return Component.translatable(KEY + ".vsync");
        }
        if (ChimeraRenderer.loadedPack() == null) return Component.translatable(KEY + ".pack");
        return ChimeraRenderer.packLacksHand() ? Component.translatable(KEY + ".hand") : null;
    }

    /** That a crash turned it off, else why a method isn't on offer; null for neither. */
    private static Component offState() {
        if (FrameGeneration.turnedOff() != null) return Component.literal(FrameGeneration.turnedOff());
        MutableComponent reasons = Component.empty();
        for (FrameGenerationMethod method : List.of(FrameGenerationMethod.DLSS, FrameGenerationMethod.FSR)) {
            String reason = FrameGeneration.unavailable(method);
            if (reason == null || method == FrameGenerationMethod.FSR && FrameGeneration.needsFsrLibraries()) continue;
            if (!reasons.getSiblings().isEmpty()) reasons.append("\n");
            reasons.append(methodName(method)).append(": " + reason);
        }
        return reasons.getSiblings().isEmpty() ? null : reasons;
    }

    /** Forgets the draft once it's applied. */
    static void applied() {
        METHOD.clear();
    }

    /** The method picked on this screen before Apply, else the saved one. */
    static FrameGenerationMethod shown() {
        return METHOD.get(ChimeraConfig.get().frameGeneration().method());
    }

    /** Whether Frame Generation can run and is on, as picked on this screen before Apply, else as saved. */
    static boolean generating() {
        FrameGenerationMethod shown = shown();
        return shown != FrameGenerationMethod.OFF && FrameGeneration.unavailable(shown) == null
                && FrameGeneration.refused(shown) == null;
    }
}
