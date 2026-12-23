// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable;

import com.mojang.blaze3d.systems.RenderSystem;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import net.chimera.render.ChimeraMainPass;
import net.chimera.render.ChimeraRenderer;
import net.chimera.render.ChimeraTextures;
import net.chimera.render.GpuTimer;
import net.chimera.render.GrownBuffer;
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
    /** The sections drawn this frame in the order of their records, nearest first. */
    private final List<ShipSection> drawn = new ArrayList<>();
    /** The layers any of them has something of. */
    private final EnumSet<TerrainRenderType> layers = EnumSet.noneOf(TerrainRenderType.class);
    private long laidOutIn = -1;
    /** The lanes whose pipeline the driver has made for {@link #madeFor}. */
    private final EnumSet<ShipLane> made = EnumSet.noneOf(ShipLane.class);
    private ShipProgram madeFor;
    /** The last frame that asked for a pipeline the driver was still making. */
    private long waitedIn = -1;

    /** Whether the last frame could have drawn every lane it asked for without waiting for the driver. */
    boolean pipelinesReady() {
        // a frame may have no shadow pass, so only the view's lanes have to have been asked for
        return madeFor == Ships.program(ShipLane.TERRAIN) && waitedIn != Ships.frame() - 1
                && made.contains(ShipLane.TERRAIN) && made.contains(ShipLane.WATER);
    }

    @Override
    public void draw(TerrainRenderType layer, boolean shadow, RenderType type, double cameraX, double cameraY,
                     double cameraZ, Matrix4f view, Matrix4f projection) {
        ShipLane lane = ShipLane.of(layer, shadow);
        ShipProgram program = Ships.program(lane);
        ChimeraMainPass pass = ChimeraRenderer.getMainPass();
        if (program == null || pass == null) return;
        try {
            if (!due(layer, lane, new Vector3d(cameraX, cameraY, cameraZ))) return;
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

    /** Whether there are ships to draw, or, while Sable draws them, a pipeline to ask the driver for. */
    private boolean due(TerrainRenderType layer, ShipLane lane, Vector3dc camera) {
        if (madeFor != Ships.program(ShipLane.TERRAIN)) {
            madeFor = Ships.program(ShipLane.TERRAIN);
            made.clear();
        }
        if (!Ships.drawing()) return !made.contains(lane);
        layOut(camera);
        return layers.contains(layer);
    }

    /** Lets go of the sections drawn last, which hold their level. */
    void forget() {
        drawn.clear();
        layers.clear();
    }

    /** Lists this frame's sections and writes their records, once a frame. */
    private void layOut(Vector3dc camera) {
        if (laidOutIn == Ships.frame()) return;
        laidOutIn = Ships.frame();
        forget();
        List<ShipRenderData> ships = new ArrayList<>(Ships.LIVE);
        ships.sort(Comparator.comparingDouble(ship ->
                ship.getSubLevel().renderPose().position().distanceSquared(camera)));
        int count = 0;
        for (ShipRenderData ship : ships) count += ship.sections().size();
        if (count == 0) return;
        int slot = Renderer.getCurrentFrame();
        while (records.size() <= slot) records.add(new GrownBuffer());
        GrownBuffer buffer = records.get(slot);
        buffer.ensure((long) count * ShipTerrainStage.RECORD_BYTES);
        for (ShipRenderData ship : ships) {
            ship.place(Ships.frame());
            ship.aim(camera);
            List<ShipSection> visible = new ArrayList<>();
            for (ShipSection section : ship.sections()) {
                if (section.isCompiled() && !section.isCompletelyEmpty()) visible.add(section);
            }
            visible.sort(Comparator.comparingDouble(ShipSection::distance));
            for (ShipSection section : visible) {
                ship.write(section, camera, buffer.address()
                        + (long) drawn.size() * ShipTerrainStage.RECORD_BYTES);
                drawn.add(section);
                for (TerrainRenderType layer : TerrainRenderType.VALUES) {
                    if (!parameters(section, layer).chimera$empty()) layers.add(layer);
                }
            }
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
        if (lane == ShipLane.SHADOW || lane == ShipLane.SHADOW_WATER) VRenderSystem.disableBlend();
        VRenderSystem.applyMVP(view, projection);
        VRenderSystem.setPrimitiveTopologyGL(GL11.GL_TRIANGLES);
        boolean open = ChimeraEntityBridge.beginDraw(layer == TerrainRenderType.TRANSLUCENT ? Family.WATER
                : Family.TERRAIN, pipeline, TerrainLayers.irisAlphaReference(layer));
        try {
            if (!open) return;
            // the atlas and the lightmap
            for (int unit : new int[] {0, 2}) {
                VTextureSelector.bindTexture(unit, ChimeraTextures.imageOrWhite(RenderSystem.getShaderTexture(unit)));
            }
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
            draw(layer);
        } finally {
            if (open) ChimeraEntityBridge.endDraw();
            type.clearRenderState();
            VRenderSystem.applyMVP(RenderSystem.getModelViewMatrix(), RenderSystem.getProjectionMatrix());
        }
    }

    private static void bind(AreaBuffer vertices, TerrainRenderType layer) {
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

    /** See-through sections go farthest first, the rest nearest first. */
    private void draw(TerrainRenderType layer) {
        boolean farthestFirst = layer == TerrainRenderType.TRANSLUCENT;
        for (int i = 0; i < drawn.size(); i++) {
            int record = farthestFirst ? drawn.size() - 1 - i : i;
            if (batch.full()) batch.submit();
            parameters(drawn.get(record), layer).chimera$drawAs(batch, record);
        }
        batch.submit();
    }

    private static TerrainBatches.Parameters parameters(ShipSection section, TerrainRenderType layer) {
        return (TerrainBatches.Parameters) section.getDrawParameters(layer);
    }
}
