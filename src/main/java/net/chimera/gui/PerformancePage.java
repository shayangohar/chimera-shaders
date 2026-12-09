// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import net.chimera.config.ChimeraConfig;
import net.chimera.config.Upscaling;
import net.chimera.dlss.Dlss;
import net.chimera.dlss.DlssGpu;
import net.chimera.dlss.DlssMode;
import net.chimera.dlss.Ngx;
import net.chimera.mixin.ChimeraVOptionScreenAccess;
import net.chimera.render.ChimeraRenderer;
import net.chimera.shaderpack.DlssPackOverrides;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.vulkanmod.config.gui.OptionBlock;
import net.vulkanmod.config.option.CyclingOption;
import net.vulkanmod.config.option.Option;
import net.vulkanmod.config.option.OptionPage;
import net.vulkanmod.config.option.RangeOption;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The Performance page of Chimera's video settings: the upscaling method, and the settings of the one picked. A
 * method's block shows only while it is picked, even before Apply.
 */
final class PerformancePage {
    /** Auto, then NGX's modes from the sharpest upscale to the fastest, and DLAA last, as NVIDIA orders them. */
    static final DlssMode[] MODES = DlssMode.values();
    static final Ngx.Preset[] MODELS = {Ngx.Preset.AUTO, Ngx.Preset.K, Ngx.Preset.M, Ngx.Preset.L};

    /** The method picked on {@code pickedOn} before Apply, which decides the blocks it shows. */
    private static Upscaling picked;
    private static Screen pickedOn;

    private PerformancePage() {}

    /** Built each time the screen opens or rebuilds, so it shows what this machine can run now. */
    static OptionPage page() {
        ChimeraConfig config = ChimeraConfig.get();
        Component blocked = blocked();
        CyclingOption<Upscaling> method = new LockableCyclingOption<>(
                Component.translatable("options.chimera.upscaling"), Upscaling.values(), config::setUpscaling,
                () -> blocked == null ? config.upscaling() : Upscaling.OFF);
        method.setTranslator(next -> Component.translatable("options.chimera.upscaling." + key(next)));
        method.setTooltip(next -> methodTooltip(next, blocked));
        method.setActivationFn(() -> blocked == null);
        method.setOnChange(() -> pick(method.getNewValue()));

        List<OptionBlock> blocks = new ArrayList<>();
        blocks.add(new OptionBlock("", new Option<?>[]{method}));
        Upscaling shown = blocked == null ? shown(config.upscaling()) : Upscaling.OFF;
        if (shown == Upscaling.DLSS) blocks.add(dlssBlock(config, method));
        String name = Component.translatable("options.chimera.page.performance").getString();
        return new OptionPage(name, blocks.toArray(OptionBlock[]::new));
    }

    private static OptionBlock dlssBlock(ChimeraConfig config, CyclingOption<Upscaling> method) {
        CyclingOption<DlssMode> mode = new LockableCyclingOption<>(
                Component.translatable("options.chimera.dlss.mode"), MODES, config::setDlssMode,
                () -> config.dlss().mode());
        mode.setTranslator(PerformancePage::modeName);
        mode.setTooltip(PerformancePage::modeTooltip);
        CyclingOption<Ngx.Preset> model = new LockableCyclingOption<>(
                Component.translatable("options.chimera.dlss.model"), MODELS, config::setDlssModel,
                () -> config.dlss().model());
        model.setTranslator(next -> Component.translatable("options.chimera.dlss.model." + key(next)));
        model.setTooltip(PerformancePage::modelTooltip);
        RangeOption sharpness = new LockableRangeOption(
                Component.translatable("options.chimera.dlss.sharpness"), 0, 100, 5,
                PerformancePage::sharpnessText, config::setDlssSharpness, () -> config.dlss().sharpness());
        sharpness.setTooltip(Component.translatable("options.chimera.dlss.sharpness.tooltip"));
        // Undo puts the method back without a rebuild
        mode.setActivationFn(() -> method.getNewValue() == Upscaling.DLSS);
        model.setActivationFn(() -> method.getNewValue() == Upscaling.DLSS);
        sharpness.setActivationFn(() -> method.getNewValue() == Upscaling.DLSS);
        String title = Component.translatable("options.chimera.upscaling.dlss").getString();
        return new OptionBlock(title, new Option<?>[]{mode, model, sharpness});
    }

    /** Runs the upscaling the page left, once the screen has applied its options. */
    static void apply() {
        picked = null;
        pickedOn = null;
        Dlss.configure(ChimeraConfig.get().dlss());
    }

    /**
     * Rebuilds the open screen's pages around {@code method}, after the click that picked it. The rebuild puts
     * the picked value back as a draft, which comes here again and must not rebuild once more.
     */
    private static void pick(Upscaling method) {
        Minecraft minecraft = Minecraft.getInstance();
        Screen screen = minecraft.screen;
        if (method == shown(ChimeraConfig.get().upscaling())) return;
        picked = method;
        pickedOn = screen;
        minecraft.execute(() -> {
            if (minecraft.screen != screen || !(screen instanceof ChimeraVOptionScreenAccess rebuilt)) return;
            rebuilt.chimera$rebuildPages();
            rebuilt.chimera$updateState();
        });
    }

    /** The method whose settings show: the one picked on this screen before Apply, else the saved one. */
    private static Upscaling shown(Upscaling saved) {
        return picked != null && pickedOn == Minecraft.getInstance().screen ? picked : saved;
    }

    /** Why no upscaling method can run, or null when DLSS can. */
    private static Component blocked() {
        if (Dlss.failed()) return Component.translatable("options.chimera.dlss.failed");
        String reason = Dlss.unavailable();
        return reason == null ? null : Component.literal(reason);
    }

    private static Component methodTooltip(Upscaling method, Component blocked) {
        MutableComponent text = Component.translatable("options.chimera.upscaling." + key(method) + ".tooltip");
        Component state = blocked != null ? blocked : method == Upscaling.DLSS ? packState() : null;
        if (state != null) text.append("\n\n").append(state.copy().withStyle(ChatFormatting.GOLD));
        return text;
    }

    /** What DLSS left of the loaded pack's own TAA; none until a pack has loaded with DLSS on. */
    private static Component packState() {
        ChimeraRenderer.LoadedPack loaded = ChimeraRenderer.loadedPack();
        if (loaded == null || !Dlss.running() || !DlssPackOverrides.enabled()) return null;
        DlssPackOverrides.Overrides dlss = loaded.options().dlss();
        String key = "options.chimera.dlss.pack." + key(dlss.state());
        return switch (dlss.state()) {
            case OFF, PARTIAL -> Component.translatable(key, dlss.family());
            case UNKNOWN -> Component.translatable(key, String.join(", ", dlss.unknown().keySet()));
            case NONE -> Component.translatable(key);
        };
    }

    private static Component modeName(DlssMode mode) {
        return Component.translatable("chimera.dlss.mode." + key(mode));
    }

    /** Auto names the mode it picks for the window as it is now. */
    private static Component modeTooltip(DlssMode mode) {
        MutableComponent text = Component.translatable("options.chimera.dlss.mode." + key(mode) + ".tooltip");
        if (mode != DlssMode.AUTO) return text;
        Ngx.Quality now = mode.quality(Minecraft.getInstance().getWindow().getWidth(),
                Minecraft.getInstance().getWindow().getHeight());
        return text.append("\n\n").append(Component.translatable("options.chimera.dlss.mode.auto.now",
                Component.translatable("chimera.dlss.mode." + key(now))).withStyle(ChatFormatting.GOLD));
    }

    /** Auto says what it picks on this GPU. */
    private static Component modelTooltip(Ngx.Preset model) {
        MutableComponent text = Component.translatable("options.chimera.dlss.model." + key(model) + ".tooltip");
        DlssGpu gpu = Dlss.gpu();
        if (model != Ngx.Preset.AUTO || gpu == null) return text;
        String picks = gpu.fp8() ? "options.chimera.dlss.model.auto.fp8" : "options.chimera.dlss.model.auto.older";
        return text.append("\n\n").append(Component.translatable(picks, gpu.name()).withStyle(ChatFormatting.GOLD));
    }

    private static Component sharpnessText(int percent) {
        return percent == 0 ? Component.translatable("options.off") : Component.literal(percent + "%");
    }

    static String key(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }
}
