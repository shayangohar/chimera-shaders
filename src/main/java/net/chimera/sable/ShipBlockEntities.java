// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.mixinterface.BlockEntityRenderDispatcherExtension;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import dev.ryanhcode.sable.sublevel.render.dispatcher.SubLevelRenderDispatcher.BlockEntityRenderer;
import java.util.List;
import net.chimera.render.ShadowCullingFrustum;
import net.chimera.render.ShipPasses;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3dc;
import org.joml.Vector3f;

/** Draws the block entities on ships from where each ship stands: in the view, and into the pack's shadow map. */
final class ShipBlockEntities implements ShipPasses.BlockEntities {
    /** Draws some of a ship's block entities. */
    private interface Aboard {
        /** @param pivot where {@code poses} stands, in the coordinates the ship's blocks are stored at */
        void draw(PoseStack poses, Matrix4fc placed, Vector3dc pivot);
    }

    /** The view's, for Sable, which draws those that render off-screen itself. */
    static void draw(Iterable<ClientSubLevel> ships, BlockEntityRenderer renderer, double cameraX, double cameraY,
                     double cameraZ, float partialTick) {
        for (ClientSubLevel ship : ships) {
            if (!(ship.getRenderData() instanceof ShipRenderData data)) continue;
            aboard(data, renderer.getBlockEntityRenderDispatcher(), cameraX, cameraY, cameraZ,
                    (poses, placed, pivot) -> {
                        for (ShipSection section : data.sections()) {
                            List<BlockEntity> found = section.getCompiledSection().getBlockEntities();
                            if (!found.isEmpty()) {
                                renderer.renderBlockEntities(found, poses, partialTick, pivot.x(), pivot.y(),
                                        pivot.z());
                            }
                        }
                    });
        }
    }

    /** As the world's cast: those of the sections the shadow pass keeps, and every one that renders off-screen. */
    @Override
    public void cast(ShadowCullingFrustum culling, double cameraX, double cameraY, double cameraZ,
                     ShipPasses.BlockEntityCaster caster) {
        if (!Ships.drawing()) return;
        for (ShipRenderData data : Ships.LIVE) {
            aboard(data, Minecraft.getInstance().getBlockEntityRenderDispatcher(), cameraX, cameraY, cameraZ,
                    (poses, placed, pivot) -> {
                        for (ShipSection section : data.sections()) {
                            List<BlockEntity> found = section.getCompiledSection().getBlockEntities();
                            if (!found.isEmpty() && kept(culling, placed, (float) (section.xOffset - pivot.x()),
                                    (float) (section.yOffset - pivot.y()), (float) (section.zOffset - pivot.z()))) {
                                for (BlockEntity blockEntity : found) caster.draw(blockEntity, poses, pivot);
                            }
                            for (BlockEntity blockEntity : section.offScreenBlockEntities()) {
                                if (!blockEntity.isRemoved()) caster.draw(blockEntity, poses, pivot);
                            }
                        }
                    });
        }
    }

    @Override
    public boolean holds(BlockEntity blockEntity) {
        return Sable.HELPER.getContainingClient(blockEntity) != null;
    }

    private static void aboard(ShipRenderData ship, BlockEntityRenderDispatcher dispatcher, double cameraX,
                               double cameraY, double cameraZ, Aboard draw) {
        Matrix4f placed = ship.getTransformation(cameraX, cameraY, cameraZ);
        Vector3dc pivot = ship.getSubLevel().renderPose().rotationPoint();
        Vector3f camera = placed.invert(new Matrix4f()).transformPosition(new Vector3f());
        PoseStack poses = new PoseStack();
        poses.mulPose(placed);
        // the distance a block entity is drawn from is measured where the ship's blocks are stored
        var positions = (BlockEntityRenderDispatcherExtension) dispatcher;
        positions.sable$setCameraPosition(new Vec3(camera.x + pivot.x(), camera.y + pivot.y(), camera.z + pivot.z()));
        try {
            draw.draw(poses, placed, pivot);
        } finally {
            positions.sable$setCameraPosition(null);
        }
    }

    /** Whether the shadow pass keeps the section at x, y, z from the pivot, as ShadowSectionQueue does the world's. */
    static boolean kept(ShadowCullingFrustum culling, Matrix4fc placed, float x, float y, float z) {
        float margin = ShadowCullingFrustum.SECTION_MARGIN;
        Vector3f min = new Vector3f();
        Vector3f max = new Vector3f();
        placed.transformAab(x - margin, y - margin, z - margin, x + 16.0F + margin, y + 16.0F + margin,
                z + 16.0F + margin, min, max);
        return culling.visible(min.x, min.y, min.z, max.x, max.y, max.z);
    }
}
