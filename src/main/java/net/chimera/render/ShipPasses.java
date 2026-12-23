// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.minecraft.client.renderer.RenderType;
import net.vulkanmod.render.vertex.TerrainRenderType;
import org.joml.Matrix4f;

/** Where Sable's ships draw among a pack's terrain. Safe to load without Sable, whose package sets the drawer. */
public final class ShipPasses {
    /** Draws the ships' blocks of one layer, in windows of its own. */
    public interface Drawer {
        void draw(TerrainRenderType layer, boolean shadow, RenderType type, double cameraX, double cameraY,
                  double cameraZ, Matrix4f view, Matrix4f projection);
    }

    private static Drawer drawer;

    private ShipPasses() {
    }

    public static void set(Drawer drawer) {
        ShipPasses.drawer = drawer;
    }

    /** Right after the world's own blocks of {@code layer}, in the shadow pass or the view. */
    public static void draw(TerrainRenderType layer, boolean shadow, RenderType type, double cameraX, double cameraY,
                            double cameraZ, Matrix4f view, Matrix4f projection) {
        if (drawer != null) drawer.draw(layer, shadow, type, cameraX, cameraY, cameraZ, view, projection);
    }
}
