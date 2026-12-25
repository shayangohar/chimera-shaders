// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui.options;

import net.chimera.upscale.Upscaler;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

/**
 * A cell that shows a name and its value in a box on the right. An option DLSS sets for the loaded pack shows
 * greyed out at DLSS's value and can't be changed; the tooltip gives the player's own.
 */
abstract class ValueCell extends OptionCell {
    static final Component SET_TO_DEFAULT = Component.translatable("options.chimera.setToDefault")
            .withStyle(ChatFormatting.GREEN);

    ValueCell(OptionContext context) {
        super(context);
    }

    /** The name, without the ": " the cell adds. */
    abstract String label();

    /** The option's own name; null for a cell of no single option, such as the profile's. */
    String optionName() {
        return null;
    }

    /** The player's value. */
    abstract Component valueText();

    /** {@code value} as the box shows it. */
    Component valueText(String value) {
        return Component.literal(value);
    }

    /** The value DLSS sets for the loaded pack, or null. */
    final String dlssValue() {
        String name = optionName();
        return name == null ? null : context.dlssValues().get(name);
    }

    /** The narrowest the value box may be. */
    abstract int minValueWidth();

    abstract boolean modified();

    /** Draws anything that belongs inside the value box, such as a slider's handle. */
    void decorateValueBox(GuiGraphics graphics, int boxX, int boxWidth) {}

    @Override
    void renderCell(GuiGraphics graphics, int mouseX, int mouseY) {
        int x = getX();
        int y = getY();
        int width = getWidth();
        String dlss = dlssValue();
        Component value = dlss == null ? valueText() : Component.literal(valueText(dlss).getString());
        int valueWidth = context.font().width(value);
        int box = Math.max(minValueWidth(), valueWidth + 8);
        OptionLook.control(graphics, x, y, width, getHeight(), dlss != null ? OptionLook.State.INSET
                : hot() ? OptionLook.State.HOVERED : OptionLook.State.NORMAL);
        OptionLook.control(graphics, x + width - (box + 2), y + 2, box, getHeight() - 4, OptionLook.State.INSET);
        if (dlss == null) decorateValueBox(graphics, x + width - box, box);
        int text = dlss != null ? OptionLook.INACTIVE : OptionLook.WHITE;
        boolean cut = drawClipped(graphics, label() + ": ", x + 6, y + 7, (width - 8) - box,
                dlss == null && modified() ? OptionLook.MODIFIED : text);
        graphics.drawString(context.font(), value, (x + width - 2) - box / 2 - valueWidth / 2, y + 7, text);
        if (!hot()) return;
        if (dlss != null) {
            setByDlssTooltip(mouseX, mouseY);
        } else {
            tooltip(cut, mouseX, mouseY);
        }
    }

    /** Says the upscaler sets the option, with the player's own value. */
    void setByDlssTooltip(int mouseX, int mouseY) {
        Component text = Component.translatable("options.chimera.setByDlss", Upscaler.name(),
                valueText().getString());
        if (isFocused()) {
            tooltipBeside(text);
        } else {
            tooltipAtMouse(text, mouseX, mouseY);
        }
    }

    /** Holding Shift offers the reset; otherwise a cut label shows in full, unless the comment is up. */
    void tooltip(boolean labelCut, int mouseX, int mouseY) {
        if (shiftDown()) {
            setToDefaultTooltip(mouseX, mouseY);
        } else if (labelCut && !context.overlay().commentShowing()) {
            fullNameTooltip(mouseX, mouseY);
        }
    }

    /** The reset offer that holding Shift shows; a toggle's stays at the mouse even when focused. */
    void setToDefaultTooltip(int mouseX, int mouseY) {
        tooltipAtMouse(SET_TO_DEFAULT, mouseX, mouseY);
    }

    void fullNameTooltip(int mouseX, int mouseY) {
        tooltipAtMouse(Component.literal(label()), mouseX, mouseY);
    }
}
