// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.vertex;

import com.mojang.blaze3d.systems.RenderSystem;
import net.vulkanmod.vulkan.util.ColorUtil;

/**
 * Reforged's putBulkData packs a quad's colour as RGBA, its fast formats' layout. A family format takes vanilla's
 * addVertex instead, which reads ARGB, so tinted items and blocks under a pack drew with red and blue swapped.
 * Item and block quads mark their bulk calls, and a family builder swaps the colour back.
 */
public final class BulkQuadColor {
    // render thread only: workers bake into fast formats
    private static int depth;

    private BulkQuadColor() {
    }

    public static void enter() {
        if (RenderSystem.isOnRenderThread()) depth++;
    }

    public static void exit() {
        if (RenderSystem.isOnRenderThread()) depth--;
    }

    /** {@code color} as a family builder's vanilla path should read it. */
    public static int forFamily(int color) {
        // swapping red and blue converts either way
        return depth > 0 && RenderSystem.isOnRenderThread() ? ColorUtil.RGBA.fromArgb32(color) : color;
    }
}
