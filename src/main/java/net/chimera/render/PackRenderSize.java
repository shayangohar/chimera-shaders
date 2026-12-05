// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

/**
 * The size a shader pack renders at: its screen-sized targets, the world draw, and viewWidth and viewHeight. The
 * window's size, or a smaller one an upscaler brings up to the window.
 */
public record PackRenderSize(int width, int height) {
    public PackRenderSize {
        width = Math.max(width, 1);
        height = Math.max(height, 1);
    }
}
