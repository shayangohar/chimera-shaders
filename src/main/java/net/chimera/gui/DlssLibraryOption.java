// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import net.chimera.dlss.Dlss;
import net.chimera.dlss.DlssDownload;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.vulkanmod.config.gui.VOptionScreen;
import net.vulkanmod.config.gui.render.GuiRenderer;
import net.vulkanmod.config.gui.widget.OptionWidget;
import net.vulkanmod.config.option.Option;
import net.vulkanmod.vulkan.util.ColorUtil;

/** The Performance page's button that downloads NVIDIA's DLSS library once the player accepts NVIDIA's licence. */
final class DlssLibraryOption extends Option<Boolean> {
    DlssLibraryOption() {
        super(Component.translatable("options.chimera.dlss.library"), unused -> { }, () -> false);
        setTranslator(unused -> label());
        setTooltip(unused -> tooltip());
    }

    @Override
    protected OptionWidget<?> createWidget() {
        return new Button(this);
    }

    private static Component label() {
        return switch (DlssDownload.state()) {
            // once done, the page rebuilds without this row
            case READY, DONE -> Component.translatable("options.chimera.dlss.library.download");
            case RUNNING -> Component.translatable("options.chimera.dlss.library.downloading", DlssDownload.percent());
            case FAILED -> Component.translatable("options.chimera.dlss.library.retry");
        };
    }

    /** After a failure, also why and where the library goes by hand. */
    private static Component tooltip() {
        MutableComponent text = Component.translatable("options.chimera.dlss.library.tooltip");
        if (DlssDownload.state() != DlssDownload.State.FAILED) return text;
        return text.append("\n\n").append(Component.translatable("options.chimera.dlss.library.failed",
                DlssDownload.failure(), Dlss.folder().toString()).withStyle(ChatFormatting.GOLD));
    }

    /** Shows NVIDIA's licence; accepting starts the download and returns to the options. */
    private static void open() {
        Minecraft minecraft = Minecraft.getInstance();
        Screen options = minecraft.screen;
        minecraft.setScreen(new DlssLicenceScreen(accepted -> {
            minecraft.setScreen(options);
            if (accepted) DlssDownload.start(minecraft, () -> rebuild(minecraft));
        }));
    }

    /** Rebuilds an open options screen, so the page offers DLSS. */
    private static void rebuild(Minecraft minecraft) {
        if (minecraft.screen instanceof VOptionScreen screen) screen.resize(minecraft, screen.width, screen.height);
    }

    private static final class Button extends OptionWidget<DlssLibraryOption> {
        Button(DlssLibraryOption option) {
            super(option, option.getName());
        }

        @Override
        public void renderWidget(double mouseX, double mouseY) {
            this.active = DlssDownload.state() != DlssDownload.State.RUNNING;
            super.renderWidget(mouseX, mouseY);
        }

        /** Keeps the tooltip while a download runs. */
        @Override
        public boolean isMouseOver(double mouseX, double mouseY) {
            return LockableRangeOption.over(this, mouseX, mouseY);
        }

        @Override
        protected void renderControls(double mouseX, double mouseY) {
            int top = this.y + 4;
            int box = this.height - 8;
            float fill = this.active && this.controlHovered ? 0.35F : 0.2F;
            int white = ColorUtil.ARGB.pack(1.0F, 1.0F, 1.0F, fill);
            GuiRenderer.fillBox(this.controlX, top, this.controlWidth, box, white);
            // VulkanMod's text white and greyed-out grey
            int colour = this.active ? -1 : -6250336;
            // a line is 7 pixels tall plus its shadow
            GuiRenderer.drawCenteredString(Minecraft.getInstance().font, label(),
                    this.controlX + this.controlWidth / 2, top + (box - 8) / 2, colour);
        }

        @Override
        public void onClick(double mouseX, double mouseY) {
            open();
        }

        @Override
        public void onRelease(double mouseX, double mouseY) {
        }

        @Override
        protected void onDrag(double mouseX, double mouseY, double deltaX, double deltaY) {
        }
    }
}
