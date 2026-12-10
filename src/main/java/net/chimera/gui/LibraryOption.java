// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import net.chimera.dlss.Dlss;
import net.chimera.dlss.DlssDownload;
import net.chimera.framegen.StreamlineDownload;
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

import java.net.URI;
import java.nio.file.Path;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/** A Performance page button that downloads NVIDIA's libraries once the player accepts NVIDIA's licence. */
final class LibraryOption extends Option<Boolean> {
    /**
     * What a button downloads: the stem of its translation keys, NVIDIA's licence page, the download's state and
     * start, and the folder the libraries go in, by hand too.
     */
    record Source(String key, URI licence, Supplier<DlssDownload.State> state, IntSupplier percent,
            Supplier<String> failure, Supplier<Path> folder, BiConsumer<Executor, Runnable> start) {
        static final Source DLSS = new Source("options.chimera.dlss.library", DlssDownload.LICENCE,
                DlssDownload::state, DlssDownload::percent, DlssDownload::failure, Dlss::folder, DlssDownload::start);
        static final Source FRAME_GENERATION = new Source("options.chimera.frameGeneration.library",
                StreamlineDownload.LICENCE, StreamlineDownload::state, StreamlineDownload::percent,
                StreamlineDownload::failure, Dlss::folder, StreamlineDownload::start);
    }

    private final Source source;

    LibraryOption(Source source) {
        super(Component.translatable(source.key()), unused -> { }, () -> false);
        this.source = source;
        setTranslator(unused -> label());
        setTooltip(unused -> tooltip());
    }

    @Override
    protected OptionWidget<?> createWidget() {
        return new Button(this);
    }

    private Component label() {
        return switch (source.state().get()) {
            // once done, the page rebuilds without this row
            case READY, DONE -> Component.translatable(source.key() + ".download");
            case RUNNING -> Component.translatable(source.key() + ".downloading", source.percent().getAsInt());
            case FAILED -> Component.translatable(source.key() + ".retry");
        };
    }

    /** After a failure, also why and where the libraries go by hand. */
    private Component tooltip() {
        MutableComponent text = Component.translatable(source.key() + ".tooltip");
        if (source.state().get() != DlssDownload.State.FAILED) return text;
        return text.append("\n\n").append(Component.translatable(source.key() + ".failed",
                source.failure().get(), source.folder().get().toString()).withStyle(ChatFormatting.GOLD));
    }

    /** Shows NVIDIA's licence; accepting starts the download and returns to the options. */
    private void open() {
        Minecraft minecraft = Minecraft.getInstance();
        Screen options = minecraft.screen;
        minecraft.setScreen(new LicenceScreen(source, accepted -> {
            minecraft.setScreen(options);
            if (accepted) source.start().accept(minecraft, () -> rebuild(minecraft));
        }));
    }

    /** Rebuilds an open options screen, so the page offers what the libraries run. */
    private static void rebuild(Minecraft minecraft) {
        if (minecraft.screen instanceof VOptionScreen screen) screen.resize(minecraft, screen.width, screen.height);
    }

    private static final class Button extends OptionWidget<LibraryOption> {
        /** VulkanMod keeps a widget's option to itself. */
        private final LibraryOption owner;

        Button(LibraryOption option) {
            super(option, option.getName());
            this.owner = option;
        }

        @Override
        public void renderWidget(double mouseX, double mouseY) {
            this.active = this.owner.source.state().get() != DlssDownload.State.RUNNING;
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
            GuiRenderer.drawCenteredString(Minecraft.getInstance().font, this.owner.label(),
                    this.controlX + this.controlWidth / 2, top + (box - 8) / 2, colour);
        }

        @Override
        public void onClick(double mouseX, double mouseY) {
            this.owner.open();
        }

        @Override
        public void onRelease(double mouseX, double mouseY) {
        }

        @Override
        protected void onDrag(double mouseX, double mouseY, double deltaX, double deltaY) {
        }
    }
}
