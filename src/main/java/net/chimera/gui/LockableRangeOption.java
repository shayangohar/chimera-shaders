// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import net.minecraft.network.chat.Component;
import net.vulkanmod.config.gui.widget.OptionWidget;
import net.vulkanmod.config.gui.widget.RangeOptionWidget;
import net.vulkanmod.config.gui.widget.VAbstractWidget;
import net.vulkanmod.config.option.RangeOption;

import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * A slider that keeps its tooltip while greyed out, as Iris's locked Max Shadow Distance does. VulkanMod's
 * OptionWidget never counts an inactive widget as hovered; clicks still need it active. The highlight checks
 * {@code active} because option widgets leave isActive() true.
 */
final class LockableRangeOption extends RangeOption {
    LockableRangeOption(Component name, int min, int max, int step, Function<Integer, Component> translator,
                        Consumer<Integer> setter, Supplier<Integer> getter) {
        super(name, min, max, step, translator, setter, getter);
    }

    @Override
    protected OptionWidget<?> createWidget() {
        return new RangeOptionWidget(this, this.name) {
            @Override
            public boolean isMouseOver(double mouseX, double mouseY) {
                return over(this, mouseX, mouseY);
            }

            @Override
            protected void renderHovering(int xPadding, int yPadding) {
                if (this.active) super.renderHovering(xPadding, yPadding);
            }
        };
    }

    /** Whether the mouse is over {@code widget}, active or not. */
    static boolean over(VAbstractWidget widget, double mouseX, double mouseY) {
        return widget.visible && mouseX >= widget.x && mouseY >= widget.y && mouseX < widget.x + widget.getWidth()
                && mouseY < widget.y + widget.getHeight();
    }
}
