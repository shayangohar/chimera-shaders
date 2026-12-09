// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

/** Keeps a VulkanMod settings tooltip on screen; the sizes are VulkanMod's. */
public final class TooltipFit {
    static final int LINE = 10;
    static final int BORDER = 3;
    static final int MARGIN = 2;

    private TooltipFit() {}

    /** {@code y}, moved so {@code lines} fit on a {@code screenHeight} screen. */
    public static int top(int y, int lines, int screenHeight) {
        int lowest = screenHeight - MARGIN - BORDER - lines * LINE;
        return Math.max(BORDER + MARGIN, Math.min(y, lowest));
    }
}
