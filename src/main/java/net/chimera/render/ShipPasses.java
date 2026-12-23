// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.minecraft.client.renderer.RenderType;
import net.vulkanmod.render.vertex.TerrainRenderType;
import org.joml.Matrix4f;

/** Where Sable's ships draw among a pack's terrain. Safe to load without Sable, whose package sets the drawer. */
public final class ShipPasses {
    /** Draws the ships' blocks of one layer, in windows of its own. */
    public interface Drawer {
        void draw(TerrainRenderType layer, RenderType type, double cameraX, double cameraY, double cameraZ,
                  Matrix4f view, Matrix4f projection);
    }

    private static Drawer drawer;

    private ShipPasses() {
    }

    public static void set(Drawer drawer) {
        ShipPasses.drawer = drawer;
    }

    /** Whether ships can be drawn at all, so that packs build programs for them. */
    static boolean wanted() {
        return drawer != null;
    }

    /** Right after the world's own blocks of {@code layer}, in the main view. */
    public static void draw(TerrainRenderType layer, RenderType type, double cameraX, double cameraY, double cameraZ,
                            Matrix4f view, Matrix4f projection) {
        if (drawer != null) drawer.draw(layer, type, cameraX, cameraY, cameraZ, view, projection);
    }
}
