// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.vulkanmod.config.gui.render.GuiRenderer;
import net.vulkanmod.config.gui.widget.OptionWidget;
import net.vulkanmod.config.option.Option;
import net.vulkanmod.vulkan.util.ColorUtil;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** An options row with a button that acts at once, where VulkanMod's rows hold a value until Apply. */
class ButtonOption extends Option<Boolean> {
    private final Supplier<Component> label;
    private final BooleanSupplier enabled;
    private final Runnable press;

    /** {@code label} and {@code enabled} are read each frame. */
    ButtonOption(Component name, Supplier<Component> label, BooleanSupplier enabled, Runnable press) {
        super(name, unused -> { }, () -> false);
        this.label = label;
        this.enabled = enabled;
        this.press = press;
        setTranslator(unused -> label.get());
    }

    @Override
    protected OptionWidget<?> createWidget() {
        return new Button(this);
    }

    private static final class Button extends OptionWidget<ButtonOption> {
        /** VulkanMod keeps a widget's option to itself. */
        private final ButtonOption owner;

        Button(ButtonOption option) {
            super(option, option.getName());
            this.owner = option;
        }

        @Override
        public void renderWidget(double mouseX, double mouseY) {
            this.active = this.owner.enabled.getAsBoolean();
            super.renderWidget(mouseX, mouseY);
        }

        /** Keeps the tooltip while the button is off. */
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
            GuiRenderer.drawCenteredString(Minecraft.getInstance().font, this.owner.label.get(),
                    this.controlX + this.controlWidth / 2, top + (box - 8) / 2, colour);
        }

        @Override
        public void onClick(double mouseX, double mouseY) {
            this.owner.press.run();
        }

        @Override
        public void onRelease(double mouseX, double mouseY) {
        }

        @Override
        protected void onDrag(double mouseX, double mouseY, double deltaX, double deltaY) {
        }
    }
}
