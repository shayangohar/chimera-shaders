// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import net.chimera.config.ChimeraConfig;
import net.chimera.config.ObjectMotion;
import net.chimera.config.Upscaling;
import net.chimera.framegen.FrameGeneration;
import net.chimera.framegen.FrameGenerationMethod;
import net.chimera.upscale.UpscaleSettings;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.vulkanmod.config.gui.OptionBlock;
import net.vulkanmod.config.option.CyclingOption;
import net.vulkanmod.config.option.Option;
import net.vulkanmod.config.option.OptionPage;
import net.vulkanmod.config.option.PerformanceImpact;
import net.vulkanmod.config.option.RangeOption;
import net.vulkanmod.config.option.SwitchOption;

import java.util.Locale;
import java.util.function.Supplier;

/**
 * Chimera's Advanced page: upscaling and Frame Generation settings few players need, open while they run, and what
 * every start gets ready.
 */
final class AdvancedPage {
    private AdvancedPage() {}

    /** Built on each open and rebuild. */
    static OptionPage page() {
        ChimeraConfig config = ChimeraConfig.get();
        Supplier<Boolean> upscales = () -> {
            Upscaling method = PerformancePage.shown(config.upscaling());
            return method != Upscaling.OFF && PerformancePage.blocked(method) == null;
        };
        CyclingOption<ObjectMotion> motion = new CyclingOption<>(
                Component.translatable("options.chimera.dlss.objectMotion"), ObjectMotion.values(),
                config::setDlssObjectMotion, () -> config.upscale().objectMotion());
        motion.setTranslator(next -> Component.translatable("options.chimera.dlss.objectMotion."
                + PerformancePage.key(next)));
        motion.setTooltip(next -> Component.translatable("options.chimera.dlss.objectMotion."
                + PerformancePage.key(next) + ".tooltip"));
        motion.setImpact(PerformanceImpact.LOW);
        RangeOption mipBias = new RangeOption(Component.translatable("options.chimera.dlss.mipBias"),
                -UpscaleSettings.MIP_BIAS_RANGE, UpscaleSettings.MIP_BIAS_RANGE, 1, AdvancedPage::mipBiasText,
                config::setDlssMipBias, () -> config.upscale().mipBias());
        mipBias.setTooltip(Component.translatable("options.chimera.dlss.mipBias.tooltip"));
        SwitchOption packTaa = new SwitchOption(Component.translatable("options.chimera.dlss.packTaa"),
                config::setDlssPackTaa, () -> config.upscale().packTaa());
        packTaa.setTooltip(Component.translatable("options.chimera.dlss.packTaa.tooltip"));
        SwitchOption post = new SwitchOption(Component.translatable("options.chimera.dlss.fullResPost"),
                config::setDlssFullResPost, () -> config.upscale().fullResPost());
        post.setTooltip(Component.translatable("options.chimera.dlss.fullResPost.tooltip"));
        post.setImpact(PerformanceImpact.MEDIUM);
        Option<?>[] options = {motion, mipBias, packTaa, post};
        for (Option<?> option : options) option.setActivationFn(upscales);
        // Frame Generation reads the same motion
        motion.setActivationFn(() -> upscales.get() || FrameGenerationOptions.generating());
        SwitchOption interfaceMask = new LockableSwitchOption(
                Component.translatable("options.chimera.frameGeneration.interfaceMask"),
                config::setFrameGenerationInterfaceMask, config::frameGenerationInterfaceMask);
        boolean amd = FrameGenerationOptions.shown() == FrameGenerationMethod.FSR;
        MutableComponent mask = Component.translatable("options.chimera.frameGeneration.interfaceMask.tooltip");
        if (amd) {
            mask.append("\n\n").append(Component.translatable("options.chimera.frameGeneration.interfaceMask.fsr")
                    .withStyle(ChatFormatting.GOLD));
        }
        interfaceMask.setTooltip(mask);
        interfaceMask.setActivationFn(() -> !amd && FrameGeneration.unavailable() == null);
        String title = Component.translatable("options.chimera.upscaling").getString();
        String generation = Component.translatable("options.chimera.frameGeneration").getString();
        String name = Component.translatable("options.chimera.page.advanced").getString();
        return new OptionPage(name, new OptionBlock[]{new OptionBlock(title, options),
                new OptionBlock(generation, new Option<?>[]{interfaceMask}), ReadyOptions.block(config)});
    }

    /** The offset in levels from quarter levels; none reads Default. */
    static Component mipBiasText(int quarters) {
        if (quarters == 0) return Component.translatable("options.chimera.dlss.mipBias.default");
        return Component.literal(String.format(Locale.ROOT, "%+.2f", quarters / 4.0F));
    }
}
