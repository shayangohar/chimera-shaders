// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable;

import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import dev.ryanhcode.sable.sublevel.render.SubLevelRenderData;
import dev.ryanhcode.sable.sublevel.render.dispatcher.SubLevelRenderDispatcher;
import foundry.veil.api.client.render.CullFrustum;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.server.packs.resources.ResourceManager;
import org.joml.Matrix4f;

/**
 * Sable's view of Chimera's ship renderer. In the level Chimera draws ships' blocks with the world's terrain
 * ({@link ShipDrawer}), so only their block entities draw when Sable asks.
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
        if (!Ships.drawing() || !PlainShips.outsideLevel()) return;
        try {
            PlainShips.draw(ships, type, cameraX, cameraY, cameraZ, view, projection);
        } catch (RuntimeException | LinkageError failure) {
            Ships.fail(failure);
        }
    }

    @Override
    public void renderAfterSections(Iterable<ClientSubLevel> ships, double cameraX, double cameraY, double cameraZ,
                                    Matrix4f view, Matrix4f projection, float partialTick) {
    }

    @Override
    public void renderBlockEntities(Iterable<ClientSubLevel> ships, BlockEntityRenderer renderer, double cameraX,
                                    double cameraY, double cameraZ, float partialTick) {
        ShipBlockEntities.draw(ships, renderer, cameraX, cameraY, cameraZ, partialTick);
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
