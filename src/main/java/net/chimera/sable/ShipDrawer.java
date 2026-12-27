// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable;

import com.mojang.blaze3d.systems.RenderSystem;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import net.chimera.render.ChimeraMainPass;
import net.chimera.render.ChimeraRenderer;
import net.chimera.render.ChimeraTextures;
import net.chimera.render.GpuTimer;
import net.chimera.render.GrownBuffer;
import net.chimera.render.ShadowCullingFrustum;
import net.chimera.render.ShipLane;
import net.chimera.render.ShipPasses;
import net.chimera.render.TerrainBatches;
import net.chimera.render.TerrainLayers;
import net.chimera.render.Uploads;
import net.chimera.render.shader.ChimeraEntityBridge;
import net.chimera.render.shader.ChimeraEntityBridge.Family;
import net.chimera.render.shader.ExpectedDraws;
import net.chimera.shaderpack.GeometryOutputPlan;
import net.chimera.shaderpack.ShipTerrainStage;
import net.minecraft.client.renderer.RenderType;
import net.vulkanmod.render.chunk.TerrainRenderState;
import net.vulkanmod.render.chunk.buffer.AreaBuffer;
import net.vulkanmod.render.vertex.TerrainRenderType;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.VRenderSystem;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.texture.VTextureSelector;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.lwjgl.opengl.GL11;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * Draws ships' sections with the pack's terrain, water and shadow programs, each layer right after the world's. In the
 * view each has a window of its own, as a ship program may write attachments the world's does not. Each drawn section
 * has a record with its transform, picked by the draw's first instance.
 */
final class ShipDrawer implements ShipPasses.Drawer {
    /** One buffer a frame slot, as the renderer records frames ahead of the GPU. */
    private final List<GrownBuffer> records = new ArrayList<>();
    private final Uploads uploads = new Uploads();
    private final TerrainBatches batch = TerrainBatches.ofSections(512);
    /** This frame's sections in the order of their records, nearest first. */
    private final List<ShipSection> drawn = new ArrayList<>();
    private final List<Aboard> ships = new ArrayList<>();
    private long laidOutIn = -1;
    /** The records of the sections the current pass sees; the shadow pass comes before the view. */
    private final BitSet seen = new BitSet();
    private long seenIn = -1;
    private boolean seenInShadow;
    /** The lanes whose pipeline the driver has made for {@link #madeFor}. */
    private final EnumSet<ShipLane> made = EnumSet.noneOf(ShipLane.class);
    private ShipProgram madeFor;
    /** The last frame that asked for a pipeline the driver was still making. */
    private long waitedIn = -1;

    /** A ship's part of the records, {@code first} to before {@code end}. */
    private record Aboard(ShipRenderData ship, int first, int end) {
    }

    /** Whether the last frame could have drawn every lane it asked for without waiting for the driver. */
    boolean pipelinesReady() {
        // a frame may have no shadow pass, so only the view's lanes have to have been asked for
        return madeFor == Ships.program(ShipLane.TERRAIN) && waitedIn != Ships.frame() - 1
                && made.contains(ShipLane.TERRAIN) && made.contains(ShipLane.WATER);
    }

    @Override
    public void draw(TerrainRenderType layer, ShadowCullingFrustum culling, RenderType type, double cameraX,
                     double cameraY, double cameraZ, Matrix4f view, Matrix4f projection) {
        boolean shadow = culling != null;
        ShipLane lane = ShipLane.of(layer, shadow);
        ShipProgram program = Ships.program(lane);
        ChimeraMainPass pass = ChimeraRenderer.getMainPass();
        if (program == null || pass == null) return;
        try {
            if (!due(layer, lane, culling, new Vector3d(cameraX, cameraY, cameraZ))) return;
            if (lane == ShipLane.WATER && !pass.translucentInputsReady(program.pipeline())) return;
            GpuTimer.push("ships", layer.name());
            try {
                GeometryOutputPlan outputs = program.built().requiresDynamicAttachments()
                        ? program.built().outputPlan() : null;
                pass.drawInFamilyWindow(() -> pass.prepareProgramImages(program.pipeline()), outputs, () -> {
                    pass.rebindMainTarget();
                    record(layer, lane, type, program, view, projection);
                });
                if (shadow) pass.recordShadowDraw();
                else pass.markWorldDrawn();
            } finally {
                GpuTimer.pop("ships", layer.name());
            }
        } catch (RuntimeException | LinkageError failure) {
            Ships.fail(failure);
        }
    }

    @Override
    public ShadowCullingFrustum.Extent withShips(ShadowCullingFrustum.Extent ground, double cameraX, double cameraY,
                                                 double cameraZ) {
        return Ships.withShips(ground, cameraX, cameraY, cameraZ);
    }

    /** Whether there is something in sight to draw, or, while Sable draws, a pipeline to ask the driver for. */
    private boolean due(TerrainRenderType layer, ShipLane lane, ShadowCullingFrustum culling, Vector3dc camera) {
        if (madeFor != Ships.program(ShipLane.TERRAIN)) {
            madeFor = Ships.program(ShipLane.TERRAIN);
            made.clear();
        }
        if (!Ships.drawing()) return !made.contains(lane);
        layOut(camera);
        look(culling, camera);
        for (int record = seen.nextSetBit(0); record >= 0; record = seen.nextSetBit(record + 1)) {
            if (!parameters(drawn.get(record), layer).chimera$empty()) return true;
        }
        return false;
    }

    /** Finds which sections the pass sees, once for all its layers; {@code culling} is null in the view. */
    private void look(ShadowCullingFrustum culling, Vector3dc camera) {
        boolean shadow = culling != null;
        if (seenIn == Ships.frame() && seenInShadow == shadow) return;
        seenIn = Ships.frame();
        seenInShadow = shadow;
        seen.clear();
        ShipCulling.Volume volume = shadow ? culling::visible
                : ShipCulling.view(camera.x(), camera.y(), camera.z());
        for (Aboard aboard : ships) {
            Matrix4f placed = aboard.ship.getTransformation(camera.x(), camera.y(), camera.z());
            Vector3dc pivot = aboard.ship.getSubLevel().renderPose().rotationPoint();
            for (int record = aboard.first; record < aboard.end; record++) {
                if (drawn.get(record).seen(volume, placed, pivot)) seen.set(record);
            }
        }
    }

    /** Lets go of the sections drawn last, which hold their level. */
    void forget() {
        drawn.clear();
        ships.clear();
        seen.clear();
        seenIn = -1;
    }

    /** Lists this frame's sections and writes their records, once a frame. */
    private void layOut(Vector3dc camera) {
        if (laidOutIn == Ships.frame()) return;
        laidOutIn = Ships.frame();
        forget();
        List<ShipRenderData> live = new ArrayList<>(Ships.LIVE);
        live.sort(Comparator.comparingDouble(ship ->
                ship.getSubLevel().renderPose().position().distanceSquared(camera)));
        int count = 0;
        for (ShipRenderData ship : live) count += ship.sections().size();
        if (count == 0) return;
        int slot = Renderer.getCurrentFrame();
        while (records.size() <= slot) records.add(new GrownBuffer());
        GrownBuffer buffer = records.get(slot);
        buffer.ensure((long) count * ShipTerrainStage.RECORD_BYTES);
        for (ShipRenderData ship : live) {
            ship.place(Ships.frame());
            ship.aim(camera);
            List<ShipSection> built = new ArrayList<>();
            for (ShipSection section : ship.sections()) {
                if (section.isCompiled() && !section.isCompletelyEmpty()) built.add(section);
            }
            built.sort(Comparator.comparingDouble(ShipSection::distanceSquared));
            int first = drawn.size();
            for (ShipSection section : built) {
                ship.write(section, camera, buffer.address()
                        + (long) drawn.size() * ShipTerrainStage.RECORD_BYTES);
                drawn.add(section);
            }
            ships.add(new Aboard(ship, first, drawn.size()));
        }
        buffer.wrote(0, (long) drawn.size() * ShipTerrainStage.RECORD_BYTES);
        buffer.upload(uploads);
        uploads.submit();
        Ships.BUILDS.sort(drawn);
    }

    private void record(TerrainRenderType layer, ShipLane lane, RenderType type, ShipProgram program, Matrix4f view,
                        Matrix4f projection) {
        GraphicsPipeline pipeline = program.pipeline();
        Renderer renderer = Renderer.getInstance();
        TerrainRenderState.prepareWorldTerrainState();
        type.setupRenderState();
        // the shadow pass blends no layer, unless the pack's program says so
        boolean shadow = lane == ShipLane.SHADOW || lane == ShipLane.SHADOW_WATER;
        if (shadow) VRenderSystem.disableBlend();
        VRenderSystem.applyMVP(view, projection);
        VRenderSystem.setPrimitiveTopologyGL(GL11.GL_TRIANGLES);
        boolean open = ChimeraEntityBridge.beginDraw(layer == TerrainRenderType.TRANSLUCENT ? Family.WATER
                : Family.TERRAIN, pipeline, TerrainLayers.irisAlphaReference(layer));
        try {
            if (!open) return;
            bindTextures();
            if (!Ships.drawing()) {
                // Sable still draws, so the driver can take its time
                if (ExpectedDraws.ready(pipeline)) made.add(lane);
                else waitedIn = Ships.frame();
                return;
            }
            AreaBuffer vertices = Ships.BUILDS.pool().getDrawBuffers().getAreaBuffer(layer);
            if (vertices == null) return;
            renderer.bindGraphicsPipeline(pipeline);
            program.sections().setUniformBuffer(records.get(Renderer.getCurrentFrame()).buffer());
            renderer.uploadAndBindUBOs(pipeline);
            bind(vertices, layer);
            // the light sees other sides of a ship than the camera, so its pass keeps every face
            draw(layer, !shadow && TerrainBatches.cullsFaces(layer));
        } finally {
            if (open) ChimeraEntityBridge.endDraw();
            type.clearRenderState();
            VRenderSystem.applyMVP(RenderSystem.getModelViewMatrix(), RenderSystem.getProjectionMatrix());
        }
    }

    /** The atlas and the lightmap, as the layer's state set them. */
    static void bindTextures() {
        for (int unit : new int[] {0, 2}) {
            VTextureSelector.bindTexture(unit, ChimeraTextures.imageOrWhite(RenderSystem.getShaderTexture(unit)));
        }
    }

    static void bind(AreaBuffer vertices, TerrainRenderType layer) {
        VkCommandBuffer commands = Renderer.getCommandBuffer();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VK10.vkCmdBindVertexBuffers(commands, 0, stack.longs(vertices.getId()), stack.longs(0));
        }
        AreaBuffer indices = Ships.BUILDS.pool().getDrawBuffers().getIndexBuffer();
        if (layer == TerrainRenderType.TRANSLUCENT && indices != null) {
            VK10.vkCmdBindIndexBuffer(commands, indices.getId(), 0, VK10.VK_INDEX_TYPE_UINT16);
        } else {
            Renderer.getDrawer().bindIndexBuffer(commands,
                    Renderer.getDrawer().getQuadsIndexBuffer().getIndexBuffer());
        }
    }

    private void draw(TerrainRenderType layer, boolean cullFaces) {
        boolean farthestFirst = layer == TerrainRenderType.TRANSLUCENT;
        for (int i = 0; i < drawn.size(); i++) {
            int record = farthestFirst ? drawn.size() - 1 - i : i;
            if (!seen.get(record)) continue;
            if (batch.full()) batch.submit();
            ShipSection section = drawn.get(record);
            parameters(section, layer).chimera$drawAs(batch, cullFaces ? section.facesInView() : -1, record);
        }
        batch.submit();
    }

    static TerrainBatches.Parameters parameters(ShipSection section, TerrainRenderType layer) {
        return (TerrainBatches.Parameters) section.getDrawParameters(layer);
    }
}
