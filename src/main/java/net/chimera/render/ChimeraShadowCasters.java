// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.chimera.mixin.ChimeraLevelRendererAccessor;
import net.chimera.render.shader.ChimeraEntityBridge;
import net.chimera.render.shader.ExpectedDraws;
import net.chimera.render.shader.FamilyBufferSource;
import net.chimera.render.shader.InstancedPasses;
import net.chimera.shaderpack.ShadowCasterDirectives;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.vulkanmod.render.chunk.RenderSection;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.SequencedMap;

/**
 * Entities and block entities in the pack shadow map, as Iris's ShadowRenderer draws them: after the opaque
 * terrain, so shadowtex1 holds them, and before the translucent layer.
 */
public final class ChimeraShadowCasters implements AutoCloseable {
    private static ChimeraShadowCasters instance;

    private final ByteBufferBuilder vertices = new ByteBufferBuilder(256 * 1024);
    private final SequencedMap<RenderType, ByteBufferBuilder> fixed = ChimeraHandRenderer.fixedBuffers();
    private final FamilyBufferSource buffers =
            new FamilyBufferSource(MultiBufferSource.immediateWithBuffers(fixed, vertices));
    // the last shadow frame's caster counts, for F3
    private int entitiesDrawn;
    private int blockEntitiesDrawn;

    /** What casters are written to while they are drawn, for a renderer that asks the game for its own; else null. */
    public static MultiBufferSource.BufferSource source() {
        return instance != null && ChimeraEntityBridge.isShadowCasterPass() && !ChimeraEntityBridge.drawsElsewhere()
                ? instance.buffers : null;
    }

    /** F3's shadow caster counts, in Iris's E and BE form. */
    static String counts() {
        return instance == null ? "E: 0, BE: 0"
                : "E: " + instance.entitiesDrawn + ", BE: " + instance.blockEntitiesDrawn;
    }

    /** Zeroes the counts at each shadow frame, so a frame that draws no casters shows none. */
    static void clearCounts() {
        if (instance != null) {
            instance.entitiesDrawn = 0;
            instance.blockEntitiesDrawn = 0;
        }
    }

    /**
     * Draws this frame's casters into the open shadow map. The light matrices are camera-relative, like the
     * terrain casters'; culling is Iris's entity shadow frustum.
     *
     * @param shade leaves out entities it covers; null to draw them all
     */
    static void render(double cameraX, double cameraY, double cameraZ, Matrix4f lightView,
                       Matrix4f lightProjection, ShadowCasterDirectives directives,
                       InstancedPasses.Casters instances, ShadowCullingFrustum culling, GroundShade shade) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) return;
        if (instance == null) instance = new ChimeraShadowCasters();
        instance.draw(minecraft, minecraft.level, cameraX, cameraY, cameraZ, lightView, lightProjection,
                directives, instances, culling, shade);
    }

    public static void destroy() {
        if (instance != null) {
            instance.close();
            instance = null;
        }
    }

    private void draw(Minecraft minecraft, ClientLevel level, double cameraX, double cameraY, double cameraZ,
                      Matrix4f lightView, Matrix4f lightProjection, ShadowCasterDirectives directives,
                      InstancedPasses.Casters instances, ShadowCullingFrustum culling, GroundShade shade) {
        asCasters(lightView, lightProjection, () -> {
            CasterFrustum frustum = new CasterFrustum(lightView, lightProjection, culling, shade);
            frustum.prepare(cameraX, cameraY, cameraZ);
            PoseStack poses = new PoseStack();
            DeltaTracker delta = minecraft.getTimer();
            drawEntities(minecraft, level, frustum, delta, directives, poses, cameraX, cameraY, cameraZ);
            if (directives.anyBlockEntities()) {
                drawBlockEntities(minecraft, delta.getGameTimeDeltaPartialTick(false), !directives.blockEntities(),
                        poses, cameraX, cameraY, cameraZ);
            }
            buffers.endFamilyBatches();
            buffers.endBatch();
            InstancedPasses.drawShadowCasters(instances);
            ExpectedDraws.request(ChimeraRenderer.getMainPass());
        });
    }

    /**
     * Flywheel's see-through casters, after the pre-translucent copy as Colorwheel draws them, so packs tint the
     * light through them as through glass in terrain.
     */
    static void drawSeeThroughInstances(Matrix4f lightView, Matrix4f lightProjection) {
        asCasters(lightView, lightProjection, InstancedPasses::drawSeeThroughShadowCasters);
    }

    /** Runs {@code draw} in the caster window, with the light's matrices. */
    private static void asCasters(Matrix4f lightView, Matrix4f lightProjection, Runnable draw) {
        if (!ChimeraEntityBridge.beginShadowCasters()) return;
        Matrix4fStack modelView = RenderSystem.getModelViewStack();
        RenderSystem.backupProjectionMatrix();
        modelView.pushMatrix();
        try {
            RenderSystem.setProjectionMatrix(lightProjection, VertexSorting.ORTHOGRAPHIC_Z);
            modelView.set(lightView);
            RenderSystem.applyModelViewMatrix();
            draw.run();
        } finally {
            ChimeraEntityBridge.endShadowCasters();
            modelView.popMatrix();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.restoreProjectionMatrix();
        }
    }

    /**
     * Iris ShadowRenderer.renderEntities: every entity the shadow frustum keeps, the camera entity included;
     * spectators cast nothing. With shadowEntities off, shadowPlayer still draws the player with its mounts.
     */
    private void drawEntities(Minecraft minecraft, ClientLevel level, Frustum frustum, DeltaTracker delta,
                              ShadowCasterDirectives directives, PoseStack poses,
                              double cameraX, double cameraY, double cameraZ) {
        EntityRenderDispatcher dispatcher = minecraft.getEntityRenderDispatcher();
        var renderer = (ChimeraLevelRendererAccessor) minecraft.levelRenderer;
        if (directives.entities()) {
            for (Entity entity : level.entitiesForRendering()) {
                if (entity instanceof AbstractClientPlayer player && player.isSpectator()) continue;
                if (dispatcher.shouldRender(entity, frustum, cameraX, cameraY, cameraZ)
                        || entity.hasIndirectPassenger(minecraft.player)) {
                    draw(renderer, level, delta, entity, poses, cameraX, cameraY, cameraZ);
                }
            }
        } else if (directives.player() && minecraft.player != null) {
            Player player = minecraft.player;
            boolean casts = !player.isSpectator()
                    && dispatcher.shouldRender(player, frustum, cameraX, cameraY, cameraZ);
            for (Entity caster : playerCasters(casts, player, player.getPassengers(), player.getVehicle())) {
                draw(renderer, level, delta, caster, poses, cameraX, cameraY, cameraZ);
            }
        }
    }

    /**
     * Iris ShadowRenderer.renderPlayerEntity's order, or nothing when the player does not cast. An invisible
     * player still draws, since its armour and held items cast.
     */
    static <E> List<E> playerCasters(boolean casts, E player, List<? extends E> passengers, E vehicle) {
        if (!casts) return List.of();
        List<E> casters = new ArrayList<>(passengers);
        if (vehicle != null) casters.add(vehicle);
        casters.add(player);
        return casters;
    }

    /** One entity as LevelRenderer.renderLevel draws it, without the outline source a glowing one takes. */
    private void draw(ChimeraLevelRendererAccessor renderer, ClientLevel level, DeltaTracker delta, Entity entity,
                      PoseStack poses, double cameraX, double cameraY, double cameraZ) {
        if (entity.tickCount == 0) {
            entity.xOld = entity.getX();
            entity.yOld = entity.getY();
            entity.zOld = entity.getZ();
        }
        float partialTick = delta.getGameTimeDeltaPartialTick(!level.tickRateManager().isEntityFrozen(entity));
        renderer.chimera$renderEntity(entity, cameraX, cameraY, cameraZ, partialTick, poses, buffers);
        this.entitiesDrawn++;
    }

    /**
     * Block entities in the shadow-culled sections, on ships and among the level's global ones, as Iris draws them.
     * lightsOnly is shadowLightBlockEntities without shadowBlockEntities.
     */
    private void drawBlockEntities(Minecraft minecraft, float partialTick, boolean lightsOnly, PoseStack poses,
                                   double cameraX, double cameraY, double cameraZ) {
        BlockEntityRenderDispatcher dispatcher = minecraft.getBlockEntityRenderDispatcher();
        for (RenderSection section : ShadowSectionQueue.blockEntitySections()) {
            for (BlockEntity blockEntity : section.getCompiledSection().getBlockEntities()) {
                draw(dispatcher, blockEntity, partialTick, lightsOnly, poses, cameraX, cameraY, cameraZ);
            }
        }
        ShipPasses.castBlockEntities(ShadowSectionQueue.culling(), cameraX, cameraY, cameraZ,
                (blockEntity, shipPoses, origin) -> draw(dispatcher, blockEntity, partialTick, lightsOnly, shipPoses,
                        origin.x(), origin.y(), origin.z()));
        var renderer = (ChimeraLevelRendererAccessor) minecraft.levelRenderer;
        Set<BlockEntity> global = renderer.chimera$globalBlockEntities();
        synchronized (global) {
            for (BlockEntity blockEntity : global) {
                if (!blockEntity.isRemoved() && !ShipPasses.holds(blockEntity)) {
                    draw(dispatcher, blockEntity, partialTick, lightsOnly, poses, cameraX, cameraY, cameraZ);
                }
            }
        }
    }

    /** {@code poses} stands at x, y, z: at the camera in the world, at its pivot on a ship. */
    private void draw(BlockEntityRenderDispatcher dispatcher, BlockEntity blockEntity, float partialTick,
                      boolean lightsOnly, PoseStack poses, double x, double y, double z) {
        if (lightsOnly && LightEmission.of(blockEntity.getBlockState()) == 0) return;
        BlockPos position = blockEntity.getBlockPos();
        poses.pushPose();
        poses.translate(position.getX() - x, position.getY() - y, position.getZ() - z);
        dispatcher.render(blockEntity, partialTick, poses, buffers);
        poses.popPose();
        this.blockEntitiesDrawn++;
    }

    @Override
    public void close() {
        buffers.close();
        vertices.close();
        fixed.values().forEach(ByteBufferBuilder::close);
    }

    /**
     * Iris's entity shadow frustum, safe zone kept whole. Like Iris it tests no projection volume, since most
     * packs scale shadow clip depth and a caster past the ortho's near or far plane still lands in their map.
     * What the ground's shade covers is left out too; vanilla asks again for a leash's other end or a beam.
     */
    private static final class CasterFrustum extends Frustum {
        private final ShadowCullingFrustum culling;
        private final GroundShade shade;
        private double cameraX;
        private double cameraY;
        private double cameraZ;

        CasterFrustum(Matrix4f view, Matrix4f projection, ShadowCullingFrustum culling, GroundShade shade) {
            super(view, projection);
            this.culling = culling;
            this.shade = shade;
        }

        @Override
        public void prepare(double x, double y, double z) {
            super.prepare(x, y, z);
            this.cameraX = x;
            this.cameraY = y;
            this.cameraZ = z;
        }

        @Override
        public boolean isVisible(AABB box) {
            float minX = (float) (box.minX - cameraX);
            float minY = (float) (box.minY - cameraY);
            float minZ = (float) (box.minZ - cameraZ);
            float maxX = (float) (box.maxX - cameraX);
            float maxY = (float) (box.maxY - cameraY);
            float maxZ = (float) (box.maxZ - cameraZ);
            return culling.forced(minX, minY, minZ, maxX, maxY, maxZ)
                    || culling.visible(minX, minY, minZ, maxX, maxY, maxZ) && (shade == null || !shade.covers(box));
        }
    }
}
