// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui.options;

import net.chimera.shaderpack.options.ShaderOption;
import net.minecraft.client.gui.navigation.CommonInputs;
import net.minecraft.network.chat.Component;

import java.util.Optional;

/** An option with a list of values, stepped by click or key and wrapping at the ends. */
class ChoiceCell extends ValueCell {
    protected final ShaderOption.Choice option;

    ChoiceCell(OptionContext context, ShaderOption.Choice option) {
        super(context);
        this.option = option;
    }

    @Override
    String label() {
        return context.text().optionName(option.name());
    }

    @Override
    String optionName() {
        return option.name();
    }

    @Override
    Component valueText() {
        return valueText(context.editor().shownChoice(option));
    }

    @Override
    Component valueText(String value) {
        return context.text().value(option, value);
    }

    @Override
    int minValueWidth() {
        return 0;
    }

    @Override
    boolean modified() {
        return context.editor().modified(option.name());
    }

    /** A choice's tooltips sit beside a cell the keyboard focused, as Iris places them. */
    @Override
    void fullNameTooltip(int mouseX, int mouseY) {
        if (isFocused()) {
            tooltipBeside(Component.literal(label()));
        } else {
            super.fullNameTooltip(mouseX, mouseY);
        }
    }

    @Override
    void setToDefaultTooltip(int mouseX, int mouseY) {
        if (isFocused()) {
            tooltipBeside(SET_TO_DEFAULT);
        } else {
            super.setToDefaultTooltip(mouseX, mouseY);
        }
    }

    @Override
    boolean press(int button) {
        if (button > 1 || dlssValue() != null) return false;
        if (shiftDown()) {
            context.editor().reset(option.name());
        } else {
            step(button == 0 ? 1 : -1);
        }
        click();
        return true;
    }

    @Override
    boolean key(int key) {
        if (!CommonInputs.selected(key) || dlssValue() != null) return false;
        if (controlDown()) {
            context.editor().reset(option.name());
        } else {
            step(shiftDown() ? -1 : 1);
        }
        click();
        return true;
    }

    private void step(int direction) {
        context.editor().set(option.name(), context.editor().cycle(option, direction));
    }

    @Override
    Optional<OptionOverlay.Comment> comment() {
        return comment(label(), "option." + option.name() + ".comment");
    }
}
