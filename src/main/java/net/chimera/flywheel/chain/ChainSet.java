// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.chain;

import dev.engine_room.flywheel.api.instance.InstancerProvider;
import dev.engine_room.flywheel.api.material.CardinalLightingMode;
import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.lib.material.CutoutShaders;
import dev.engine_room.flywheel.lib.material.SimpleMaterial;
import dev.engine_room.flywheel.lib.memory.MemoryBlock;
import dev.engine_room.flywheel.lib.model.SimpleQuadMesh;
import dev.engine_room.flywheel.lib.model.SingleMeshModel;
import dev.engine_room.flywheel.lib.vertex.FullVertexView;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/** One chain conveyor visual's chains, kept up with the conveyor each game tick. */
public final class ChainSet {
    private final List<ChainInstance> chains = new ArrayList<>();
    private List<ChainConveyors.Link> built = List.of();
    private boolean drawing;

    /**
     * The visual's tick, on Flywheel's workers: builds, refreshes or drops the chains. A conveyor on a moving
     * structure keeps Create's, as its camera distance and light are not the level's.
     */
    public void tick(BlockEntity conveyor, BlockPos visualPosition, InstancerProvider instancers, boolean embedded) {
        if (embedded || !Chains.wanted()) {
            delete(conveyor);
            return;
        }
        List<ChainConveyors.Link> links = ChainConveyors.links(conveyor);
        // mid-rewrite: the chains stay as they were until the next tick
        if (links == null) return;
        if (!links.equals(built)) build(conveyor, visualPosition, instancers, links);
        float scroll = Math.abs(ChainConveyors.speed(conveyor)) / 360.0F;
        Level level = conveyor.getLevel();
        BlockPos at = conveyor.getBlockPos();
        int light = light(level, at);
        for (int n = 0; n < chains.size(); n++) {
            ChainInstance chain = chains.get(n);
            int endLight = light(level, at.offset(built.get(n).offset()));
            if (chain.scroll != scroll || chain.light != light || chain.endLight != endLight) {
                chain.scroll = scroll;
                chain.light = light;
                chain.endLight = endLight;
                chain.setChanged();
            }
        }
        if (!drawing) {
            // after the instances exist, so no frame goes without the chains
            Chains.drawing(conveyor);
            drawing = true;
        }
    }

    /** Hands the chains back to Create's renderer, then drops them. */
    public void delete(BlockEntity conveyor) {
        if (drawing) {
            Chains.stopped(conveyor);
            drawing = false;
        }
        chains.forEach(ChainInstance::delete);
        chains.clear();
        built = List.of();
    }

    private void build(BlockEntity conveyor, BlockPos visualPosition, InstancerProvider instancers,
                       List<ChainConveyors.Link> links) {
        chains.forEach(ChainInstance::delete);
        chains.clear();
        for (ChainConveyors.Link link : links) {
            ChainInstance chain = instancers.instancer(ChainInstance.TYPE, Mesh.MODEL).createInstance();
            pose(chain.pose, visualPosition, conveyor.getBlockPos(), link);
            BlockPos offset = link.offset();
            chain.middle.set(visualPosition.getX() + 0.5F + offset.getX() / 2.0F,
                    visualPosition.getY() + 0.5F + offset.getY() / 2.0F,
                    visualPosition.getZ() + 0.5F + offset.getZ() / 2.0F);
            chain.span = link.length();
            chains.add(chain);
        }
        built = links;
    }

    /** ChainConveyorRenderer.renderChains's and renderChain's transforms, from the conveyor at {@code visual}. */
    static Matrix4f pose(Matrix4f pose, BlockPos visual, BlockPos conveyor, ChainConveyors.Link link) {
        Vec3 diff = link.end().subtract(link.start());
        float yaw = (float) (Mth.RAD_TO_DEG * Mth.atan2(diff.x, diff.z));
        float pitch = (float) (Mth.RAD_TO_DEG * Mth.atan2(diff.y, diff.multiply(1, 0, 1).length()));
        Vec3 start = link.start().subtract(Vec3.atCenterOf(conveyor));
        return pose.translation(visual.getX(), visual.getY(), visual.getZ())
                .translate(0.5F, 0.5F, 0.5F)
                .translate((float) start.x, (float) start.y, (float) start.z)
                .rotateY(yaw * Mth.DEG_TO_RAD)
                .rotateX((90 - pitch) * Mth.DEG_TO_RAD)
                .rotateY(45 * Mth.DEG_TO_RAD)
                .translate(0, 0.5F, 0)
                .translate(-0.5F, -0.5F, -0.5F)
                .translate(0.5F, 0, 0.5F);
    }

    private static int light(Level level, BlockPos at) {
        return LightTexture.pack(level.getBrightness(LightLayer.BLOCK, at), level.getBrightness(LightLayer.SKY, at));
    }

    /** The unit chain: Create's four quads with a radius and length of 1, in its vertex order. */
    static final class Mesh {
        static final int VERTICES = 16;
        static final Model MODEL = new SingleMeshModel(new SimpleQuadMesh(vertices(), "chimera:chain"),
                SimpleMaterial.builder()
                        .texture(ResourceLocation.withDefaultNamespace("textures/block/chain.png"))
                        .cutout(CutoutShaders.HALF)
                        .useOverlay(false)
                        .cardinalLightingMode(CardinalLightingMode.OFF)
                        .build());

        private Mesh() {
        }

        static FullVertexView vertices() {
            MemoryBlock data = MemoryBlock.malloc(VERTICES * FullVertexView.STRIDE);
            FullVertexView view = new FullVertexView();
            view.ptr(data.ptr());
            view.vertexCount(VERTICES);
            view.nativeMemoryOwner(data);
            // renderPart: each plane once each way round, the second with its U shifted along the texture
            quad(view, 0, 0, 1, 0, -1);
            quad(view, 4, 0, -1, 0, 1);
            quad(view, 8, 1, 0, -1, 0);
            quad(view, 12, -1, 0, 1, 0);
            return view;
        }

        /** renderQuad's corners, top and bottom of the minimum edge then of the maximum. */
        private static void quad(FullVertexView view, int first, float minX, float minZ, float maxX, float maxZ) {
            vertex(view, first, minX, 1, minZ, 1, 0);
            vertex(view, first + 1, minX, 0, minZ, 1, 1);
            vertex(view, first + 2, maxX, 0, maxZ, 0, 1);
            vertex(view, first + 3, maxX, 1, maxZ, 0, 0);
        }

        private static void vertex(FullVertexView view, int index, float x, float y, float z, float u, float v) {
            view.x(index, x);
            view.y(index, y);
            view.z(index, z);
            view.r(index, 1);
            view.g(index, 1);
            view.b(index, 1);
            view.a(index, 1);
            view.u(index, u);
            view.v(index, v);
            view.overlay(index, OverlayTexture.NO_OVERLAY);
            view.light(index, 0);
            view.normalX(index, 0);
            view.normalY(index, 1);
            view.normalZ(index, 0);
        }
    }
}
