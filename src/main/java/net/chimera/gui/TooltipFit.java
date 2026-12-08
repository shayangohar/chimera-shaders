// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

/** Keeps a VulkanMod settings tooltip on screen: it draws 10 px lines from its top, inside a 3 px border. */
public final class TooltipFit {
    static final int LINE = 10;
    static final int BORDER = 3;
    static final int MARGIN = 2;

    private TooltipFit() {}

    /** The top for {@code lines} drawn from {@code y}, raised to end above a {@code screenHeight} screen's edge. */
    public static int top(int y, int lines, int screenHeight) {
        int lowest = screenHeight - MARGIN - BORDER - lines * LINE;
        return Math.max(BORDER + MARGIN, Math.min(y, lowest));
    }
}
