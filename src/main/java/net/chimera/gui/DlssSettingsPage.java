// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import net.chimera.config.ChimeraConfig;
import net.chimera.dlss.Dlss;
import net.chimera.dlss.Ngx;
import net.chimera.render.ChimeraRenderer;
import net.chimera.shaderpack.DlssPackOverrides;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.vulkanmod.config.gui.OptionBlock;
import net.vulkanmod.config.option.CyclingOption;
import net.vulkanmod.config.option.Option;
import net.vulkanmod.config.option.OptionPage;
import net.vulkanmod.config.option.SwitchOption;

import java.util.Locale;

/** The DLSS page of Chimera's video settings: DLSS on or off, its mode and its model. */
final class DlssSettingsPage {
    /** From the sharpest to the fastest. */
    static final Ngx.Quality[] MODES = {Ngx.Quality.DLAA, Ngx.Quality.QUALITY, Ngx.Quality.BALANCED,
            Ngx.Quality.PERFORMANCE, Ngx.Quality.ULTRA_PERFORMANCE};
    static final Ngx.Preset[] MODELS = {Ngx.Preset.AUTO, Ngx.Preset.K, Ngx.Preset.M, Ngx.Preset.L};

    private DlssSettingsPage() {}

    /** Built each time the screen opens, so it shows whether DLSS can run now and what the loaded pack does. */
    static OptionPage page() {
        ChimeraConfig config = ChimeraConfig.get();
        Component blocked = blocked();
        SwitchOption enabled = new LockableSwitchOption(Component.translatable("options.chimera.dlss"),
                on -> config.setDlss(config.dlss().withEnabled(on)), () -> blocked == null && config.dlss().enabled());
        enabled.setActivationFn(() -> blocked == null);
        enabled.setTooltip(on -> enabledTooltip(blocked));

        CyclingOption<Ngx.Quality> mode = new LockableCyclingOption<>(
                Component.translatable("options.chimera.dlss.mode"), MODES,
                next -> config.setDlss(config.dlss().withMode(next)), () -> config.dlss().mode());
        mode.setTranslator(DlssSettingsPage::modeName);
        mode.setTooltip(next -> Component.translatable("options.chimera.dlss.mode." + key(next) + ".tooltip"));
        mode.setActivationFn(() -> blocked == null && enabled.getNewValue());

        CyclingOption<Ngx.Preset> model = new LockableCyclingOption<>(
                Component.translatable("options.chimera.dlss.model"), MODELS,
                next -> config.setDlss(config.dlss().withModel(next)), () -> config.dlss().model());
        model.setTranslator(next -> Component.translatable("options.chimera.dlss.model." + key(next)));
        model.setTooltip(next -> Component.translatable("options.chimera.dlss.model." + key(next) + ".tooltip"));
        model.setActivationFn(() -> blocked == null && enabled.getNewValue());

        // mode and model follow the switch before Apply
        enabled.setOnChange(() -> {
            mode.updateActiveState();
            model.updateActiveState();
        });
        String name = Component.translatable("options.chimera.page.dlss").getString();
        return new OptionPage(name, new OptionBlock[]{new OptionBlock("", new Option<?>[]{enabled, mode, model})});
    }

    /** Runs DLSS as the page left it, once the screen has applied its options. */
    static void apply() {
        Dlss.configure(ChimeraConfig.get().dlss());
    }

    /** Why the switch is greyed out, or null when DLSS can run. */
    private static Component blocked() {
        if (Dlss.failed()) return Component.translatable("options.chimera.dlss.failed");
        String reason = Dlss.unavailable();
        return reason == null ? null : Component.translatable("options.chimera.dlss.unavailable", reason);
    }

    private static Component enabledTooltip(Component blocked) {
        MutableComponent text = Component.translatable("options.chimera.dlss.tooltip");
        Component state = blocked != null ? blocked : packState();
        if (state != null) text.append("\n\n").append(state.copy().withStyle(ChatFormatting.GOLD));
        return text;
    }

    /** What DLSS left of the loaded pack's own TAA; none until a pack has loaded with DLSS on. */
    private static Component packState() {
        ChimeraRenderer.LoadedPack loaded = ChimeraRenderer.loadedPack();
        if (loaded == null || Dlss.quality() == null || !DlssPackOverrides.enabled()) return null;
        DlssPackOverrides.Overrides dlss = loaded.options().dlss();
        String key = "options.chimera.dlss.pack." + dlss.state().name().toLowerCase(Locale.ROOT);
        return switch (dlss.state()) {
            case OFF, PARTIAL -> Component.translatable(key, dlss.family());
            case UNKNOWN -> Component.translatable(key, String.join(", ", dlss.unknown().keySet()));
            case NONE -> Component.translatable(key);
        };
    }

    static Component modeName(Ngx.Quality mode) {
        return Component.translatable("chimera.dlss.mode." + key(mode));
    }

    static String key(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }
}
