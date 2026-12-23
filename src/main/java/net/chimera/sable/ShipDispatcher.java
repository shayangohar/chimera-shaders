// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.ryanhcode.sable.mixinterface.BlockEntityRenderDispatcherExtension;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import dev.ryanhcode.sable.sublevel.render.SubLevelRenderData;
import dev.ryanhcode.sable.sublevel.render.dispatcher.SubLevelRenderDispatcher;
import foundry.veil.api.client.render.CullFrustum;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3dc;
import org.joml.Vector3f;

/**
 * Sable's view of Chimera's ship renderer. Chimera draws ships' blocks with the world's terrain ({@link ShipDrawer}),
 * so only their block entities draw when Sable asks.
 */
final class ShipDispatcher implements SubLevelRenderDispatcher {
    /** Must not throw: Sable crashes the game when it does. */
    @Override
    public SubLevelRenderData createRenderData(ClientSubLevel ship) {
        ShipRenderData data = Ships.takePrepared(ship);
        if (data == null) data = new ShipRenderData(ship);
        Ships.build(data, Minecraft.getInstance().gameRenderer.getMainCamera());
        return data;
    }

    @Override
    public SubLevelRenderData resize(ClientSubLevel ship, SubLevelRenderData data) {
        if (data instanceof ShipRenderData ours) {
            ours.resize();
            Ships.build(ours, Minecraft.getInstance().gameRenderer.getMainCamera());
            return ours;
        }
        data.close();
        return createRenderData(ship);
    }

    @Override
    public void updateCulling(Iterable<ClientSubLevel> ships, double cameraX, double cameraY, double cameraZ,
                              CullFrustum frustum, boolean spectator) {
    }

    @Override
    public void renderSectionLayer(Iterable<ClientSubLevel> ships, RenderType type, ShaderInstance shader,
                                   double cameraX, double cameraY, double cameraZ, Matrix4f view,
                                   Matrix4f projection, float partialTick) {
    }

    @Override
    public void renderAfterSections(Iterable<ClientSubLevel> ships, double cameraX, double cameraY, double cameraZ,
                                    Matrix4f view, Matrix4f projection, float partialTick) {
    }

    @Override
    public void renderBlockEntities(Iterable<ClientSubLevel> ships, BlockEntityRenderer renderer, double cameraX,
                                    double cameraY, double cameraZ, float partialTick) {
        var positions = (BlockEntityRenderDispatcherExtension) renderer.getBlockEntityRenderDispatcher();
        try {
            for (ClientSubLevel ship : ships) {
                if (ship.getRenderData() instanceof ShipRenderData data) {
                    renderBlockEntities(data, renderer, positions, cameraX, cameraY, cameraZ, partialTick);
                }
            }
        } finally {
            positions.sable$setCameraPosition(null);
        }
    }

    private static void renderBlockEntities(ShipRenderData data, BlockEntityRenderer renderer,
                                            BlockEntityRenderDispatcherExtension positions, double cameraX,
                                            double cameraY, double cameraZ, float partialTick) {
        Matrix4f placed = data.getTransformation(cameraX, cameraY, cameraZ);
        Vector3dc pivot = data.getSubLevel().renderPose().rotationPoint();
        Vector3f camera = placed.invert(new Matrix4f()).transformPosition(new Vector3f());
        // the distance a block entity is drawn from is measured where the ship's blocks are stored
        positions.sable$setCameraPosition(new Vec3(camera.x + pivot.x(), camera.y + pivot.y(), camera.z + pivot.z()));
        PoseStack poses = new PoseStack();
        poses.mulPose(placed);
        for (ShipSection section : data.sections()) {
            List<BlockEntity> found = section.getCompiledSection().getBlockEntities();
            if (!found.isEmpty()) {
                renderer.renderBlockEntities(found, poses, partialTick, pivot.x(), pivot.y(), pivot.z());
            }
        }
    }

    @Override
    public void addDebugInfo(Consumer<String> lines) {
        lines.accept("Chimera ships: " + Ships.LIVE.size());
    }

    @Override
    public void onResourceManagerReload(ResourceManager resources) {
    }

    @Override
    public void free() {
    }
}
