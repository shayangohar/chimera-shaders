// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.vulkanmod.render.vertex.TerrainRenderType;
import org.joml.Matrix4f;
import org.joml.Vector3dc;

/** Where Sable's ships draw in a pack's passes. Safe to load without Sable, whose package sets what draws them. */
public final class ShipPasses {
    /** Draws the ships' blocks of one layer, in windows of its own. */
    public interface Drawer {
        /** @param culling what the shadow pass sees; null in the view */
        void draw(TerrainRenderType layer, ShadowCullingFrustum culling, RenderType type, double cameraX,
                  double cameraY, double cameraZ, Matrix4f view, Matrix4f projection);

        /**
         * {@code ground} with room for every ship of the level, whoever draws it, or null while where one stands is
         * not known.
         */
        ShadowCullingFrustum.Extent withShips(ShadowCullingFrustum.Extent ground, double cameraX, double cameraY,
                                              double cameraZ);
    }

    /** Draws a block entity with {@code poses} at {@code origin}, in the coordinates its level keeps it at. */
    public interface BlockEntityCaster {
        void draw(BlockEntity blockEntity, PoseStack poses, Vector3dc origin);
    }

    public interface BlockEntities {
        /** Passes {@code caster} those {@code culling} keeps, each with its ship's poses. */
        void cast(ShadowCullingFrustum culling, double cameraX, double cameraY, double cameraZ,
                  BlockEntityCaster caster);

        /** Whether a ship carries {@code blockEntity}, so that it does not show where its level keeps it. */
        boolean holds(BlockEntity blockEntity);
    }

    private static Drawer drawer;
    private static BlockEntities blockEntities;

    private ShipPasses() {
    }

    public static void set(Drawer drawer, BlockEntities blockEntities) {
        ShipPasses.drawer = drawer;
        ShipPasses.blockEntities = blockEntities;
    }

    /** Right after the world's own blocks of {@code layer}, in the shadow pass or the view. */
    public static void draw(TerrainRenderType layer, boolean shadow, RenderType type, double cameraX, double cameraY,
                            double cameraZ, Matrix4f view, Matrix4f projection) {
        if (drawer == null) return;
        drawer.draw(layer, shadow ? ShadowSectionQueue.culling() : null, type, cameraX, cameraY, cameraZ, view,
                projection);
    }

    /** All there is to shade: {@code ground}, and ships, which go past it. Null when that is not known. */
    static ShadowCullingFrustum.Extent withShips(ShadowCullingFrustum.Extent ground, double cameraX, double cameraY,
                                                 double cameraZ) {
        return drawer == null ? ground : drawer.withShips(ground, cameraX, cameraY, cameraZ);
    }

    static void castBlockEntities(ShadowCullingFrustum culling, double cameraX, double cameraY, double cameraZ,
                                  BlockEntityCaster caster) {
        if (blockEntities != null) blockEntities.cast(culling, cameraX, cameraY, cameraZ, caster);
    }

    static boolean holds(BlockEntity blockEntity) {
        return blockEntities != null && blockEntities.holds(blockEntity);
    }
}
