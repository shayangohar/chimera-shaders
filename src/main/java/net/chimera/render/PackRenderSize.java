// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

/** The size a shader pack renders at: the window's, or a smaller one an upscaler brings up to it. */
public record PackRenderSize(int width, int height) {
    public PackRenderSize {
        width = Math.max(width, 1);
        height = Math.max(height, 1);
    }
}
