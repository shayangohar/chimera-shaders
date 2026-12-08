// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import net.minecraft.network.chat.Component;
import net.vulkanmod.config.gui.widget.OptionWidget;
import net.vulkanmod.config.gui.widget.SwitchOptionWidget;
import net.vulkanmod.config.option.SwitchOption;

import java.util.function.Consumer;
import java.util.function.Supplier;

/** A switch that keeps its tooltip while greyed out, so it can say why (LockableRangeOption). */
final class LockableSwitchOption extends SwitchOption {
    LockableSwitchOption(Component name, Consumer<Boolean> setter, Supplier<Boolean> getter) {
        super(name, setter, getter);
    }

    @Override
    protected OptionWidget<?> createWidget() {
        return new SwitchOptionWidget(this, this.name) {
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
