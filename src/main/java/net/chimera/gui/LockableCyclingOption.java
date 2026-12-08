// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import net.minecraft.network.chat.Component;
import net.vulkanmod.config.gui.widget.CyclingOptionWidget;
import net.vulkanmod.config.gui.widget.OptionWidget;
import net.vulkanmod.config.option.CyclingOption;

import java.util.function.Consumer;
import java.util.function.Supplier;

/** A cycling choice that keeps its tooltip while greyed out, so each value still explains itself. */
final class LockableCyclingOption<E> extends CyclingOption<E> {
    LockableCyclingOption(Component name, E[] values, Consumer<E> setter, Supplier<E> getter) {
        super(name, values, setter, getter);
    }

    @Override
    protected OptionWidget<?> createWidget() {
        return new CyclingOptionWidget(this, this.name) {
            @Override
            public boolean isMouseOver(double mouseX, double mouseY) {
                return this.visible && mouseX >= this.x && mouseY >= this.y
                        && mouseX < this.x + this.width && mouseY < this.y + this.height;
            }

            @Override
            protected void renderHovering(int xPadding, int yPadding) {
                if (this.active) super.renderHovering(xPadding, yPadding);
            }
        };
    }
}
