// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// The draw order and texture set-up follow Flywheel's InstancedDrawManager and TextureBinder,
// Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

package net.chimera.flywheel;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.engine_room.flywheel.api.backend.Engine;
import dev.engine_room.flywheel.api.material.Material;
import dev.engine_room.flywheel.api.material.Transparency;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import net.chimera.render.shader.ChimeraEntityBridge;
import net.chimera.render.shader.ChimeraEntityBridge.Family;
import net.chimera.render.shader.InstancedPasses;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.vulkanmod.gl.GlTexture;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.VRenderSystem;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.shader.descriptor.UBO;
import net.vulkanmod.vulkan.texture.VTextureSelector;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.joml.Matrix4fc;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;

/**
 * Draws an engine's instances into VulkanMod's passes. Without a shader pack the programs are Flywheel's own
 * material shaders; while a pack renders the level they are the pack's block-entity programs ({@link PackLanes}),
 * drawn in three of its passes. Pipelines and their state are VulkanMod's; the mesh binds and the instanced
 * draws are recorded raw, since VulkanMod's own draw helpers draw one instance.
 */
final class VulkanDrawer implements FlywheelEngine.Drawer, InstancedPasses.Drawer {
    private static final Predicate<Material> OPAQUE = material -> material.transparency() == Transparency.OPAQUE;
    private static final Predicate<Material> UNORDERED =
            material -> material.transparency() == Transparency.ORDER_INDEPENDENT;

    private final UniformBlock block = new UniformBlock();
    private final GameUniforms uniforms = new GameUniforms(block);
    private final List<SlotData<GrownBuffer>> slots = new ArrayList<>();
    /**
     * The shadow pass's own copies. It runs before Flywheel has this frame's instances ready, so it draws what
     * the last frame prepared, and that must not change under it when this frame's are copied.
     */
    private final List<SlotData<GrownBuffer>> casterSlots = new ArrayList<>();
    /** What a pack's later passes draw: the last frame drawn under it, and the slot that holds its copy. */
    private FlywheelEngine.Frame shown;
    /** The slot holding the copy of the frame last drawn, with or without a pack; null when it drew nothing. */
    private SlotData<GrownBuffer> current;
    private boolean translucentDue;
    private boolean castersDue;
    private boolean begun;

    @Override
    public void draw(FlywheelEngine.Frame frame) {
        // every frame, so the next one's "previous frame" values are this one's
        uniforms.write(frame.context(), frame.renderOrigin());
        // a pack draws the level only; a scene in a screen is drawn as without one
        boolean pack = FlywheelBackend.packLoaded() && ChimeraEntityBridge.renderingLevel();
        shown = pack && !frame.draws().isEmpty() ? frame : null;
        translucentDue = shown != null;
        castersDue = shown != null;
        current = null;
        if (frame.draws().isEmpty()) return;
        current = sync(slots, frame);
        if (!pack) {
            // as Flywheel orders them: everything else first, then what asked for order-independent blending
            List<DrawCall> calls = calls(frame, UNORDERED.negate());
            calls.addAll(calls(frame, UNORDERED));
            drawPlain(current, calls);
            return;
        }
        InstancedPasses.set(this);
        if (!drawPack(List.of(Family.BLOCK), calls(frame, OPAQUE), frame.context().modelView(), current)) {
            throw new IllegalStateException("the shader pack has no block-entity program");
        }
    }

    /** The listed draws whose material is {@code wanted} and whose mesh has something to draw. */
    private static List<DrawCall> calls(FlywheelEngine.Frame frame, Predicate<Material> wanted) {
        List<DrawCall> calls = new ArrayList<>();
        for (int i = 0; i < frame.draws().size(); i++) {
            InstancedDraw draw = frame.draws().get(i);
            if (wanted.test(draw.material) && draw.mesh.drawable()) calls.add(DrawCall.of(i, draw));
        }
        return calls;
    }

    @Override
    public void drawTranslucent() {
        if (!translucentDue) return;
        translucentDue = false;
        laterPass(() -> drawPack(List.of(Family.BLOCK_TRANSLUCENT, Family.BLOCK), calls(shown, OPAQUE.negate()),
                shown.context().modelView(), current));
    }

    @Override
    public void drawShadowCasters() {
        if (!castersDue) return;
        castersDue = false;
        // a pack without a caster program for block entities casts no shadow from instances
        laterPass(() -> drawPack(List.of(Family.SHADOW_BLOCK, Family.SHADOW_ENTITIES),
                calls(shown, material -> true), null, sync(casterSlots, shown)));
    }

    /** A pass outside Flywheel's own hook, where a failure has nobody else to catch it. */
    private void laterPass(Runnable pass) {
        try {
            pass.run();
        } catch (RuntimeException failure) {
            shown = null;
            translucentDue = false;
            castersDue = false;
            FlywheelBackend.demote(failure);
        }
    }

    /** Copies what the engine last prepared into this frame slot's buffers of {@code each}. */
    private SlotData<GrownBuffer> sync(List<SlotData<GrownBuffer>> each, FlywheelEngine.Frame frame) {
        int index = Renderer.getCurrentFrame();
        while (each.size() <= index) each.add(new SlotData<>(GrownBuffer::new));
        each.get(index).sync(block, frame.instancers(), frame.embeddings(), frame.light());
        return each.get(index);
    }

    /** With Flywheel's own programs, into whatever VulkanMod is drawing to. */
    private void drawPlain(SlotData<GrownBuffer> slot, List<DrawCall> calls) {
        begin(slot);
        try {
            for (DrawCall call : calls) {
                Programs.Program program = Programs.get(call.program());
                record(slot, call, program.buffers(), program.pipeline());
            }
        } finally {
            end();
        }
    }

    /** With the pack's programs, in its pass; false when the pack installed none of {@code lanes}. */
    private boolean drawPack(List<Family> lanes, List<DrawCall> calls, Matrix4fc view, SlotData<GrownBuffer> slot) {
        try {
            return PackLanes.draw(lanes, calls, view, shown, () -> begin(slot), (call, program) ->
                    record(slot, call, program.buffers(), program.entity().pipeline()));
        } finally {
            end();
        }
    }

    /** Binds the slot's meshes and the game's overlay and light textures for the draws that follow. */
    private void begin(SlotData<GrownBuffer> slot) {
        begun = true;
        // whatever drew last may have left strips, lines or another unit behind
        VRenderSystem.setPrimitiveTopology(VertexFormat.Mode.TRIANGLES);
        VRenderSystem.setPolygonModeGL(GL11.GL_FILL);
        RenderSystem.activeTexture(GL13.GL_TEXTURE0);
        GameRenderer game = Minecraft.getInstance().gameRenderer;
        game.overlayTexture().setupOverlayColor();
        game.lightTexture().turnOnLightLayer();
        VTextureSelector.bindTexture(Programs.OVERLAY_UNIT, image(RenderSystem.getShaderTexture(1)));
        VTextureSelector.bindTexture(Programs.LIGHT_UNIT, image(RenderSystem.getShaderTexture(2)));
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VK10.vkCmdBindVertexBuffers(Renderer.getCommandBuffer(), 0, stack.longs(slot.vertices.buffer().getId()),
                    stack.longs(0));
            VK10.vkCmdBindIndexBuffer(Renderer.getCommandBuffer(), slot.indices.buffer().getId(), 0,
                    VK10.VK_INDEX_TYPE_UINT32);
        }
    }

    private void end() {
        if (!begun) return;
        begun = false;
        MaterialState.reset();
        GameRenderer game = Minecraft.getInstance().gameRenderer;
        game.overlayTexture().teardownOverlayColor();
        game.lightTexture().turnOffLightLayer();
    }

    /** Records {@code call} with {@code pipeline}, whose buffers are {@code buffers}. */
    private void record(SlotData<GrownBuffer> slot, DrawCall call, List<UBO> buffers, GraphicsPipeline pipeline) {
        Programs.attach(buffers, slot);
        slot.draws.offset(call.index() * SlotData.DRAW_STEP);
        Material material = call.material();
        MaterialState.apply(material);
        AbstractTexture texture = Minecraft.getInstance().getTextureManager().getTexture(call.texture());
        texture.setFilter(material.blur(), material.mipmap());
        VTextureSelector.bindTexture(Programs.DIFFUSE_UNIT, image(texture.getId()));
        if (call.overlay() != null) {
            VTextureSelector.bindTexture(Programs.CRUMBLING_UNIT, image(Minecraft.getInstance().getTextureManager()
                    .getTexture(call.overlay()).getId()));
        }
        Renderer renderer = Renderer.getInstance();
        renderer.bindGraphicsPipeline(pipeline);
        renderer.uploadAndBindUBOs(pipeline);
        MeshPool.Entry mesh = call.draw().mesh;
        VK10.vkCmdDrawIndexed(Renderer.getCommandBuffer(), mesh.mesh.indexCount(), call.instances(),
                mesh.firstIndex(), mesh.baseVertex(), call.firstInstance());
        Renderer.recordRasterWrite();
    }

    /** The image behind one of the game's texture ids; white where the game has none yet. */
    private static VulkanImage image(int textureId) {
        GlTexture texture = GlTexture.getTexture(textureId);
        VulkanImage image = texture == null ? null : texture.getVulkanImage();
        return image == null ? VTextureSelector.getWhiteTexture() : image;
    }

    @Override
    public void drawCrumbling(FlywheelEngine.Frame frame, List<Engine.CrumblingBlock> blocks) {
        if (current == null) return;
        boolean pack = shown != null;
        List<DrawCall> calls = Crumbling.calls(frame, blocks, current, pack);
        if (calls.isEmpty()) return;
        if (pack) {
            // a pack without a program for the overlay draws none over instances
            drawPack(List.of(Family.DAMAGED_BLOCK), calls, frame.context().modelView(), current);
        } else {
            drawPlain(current, calls);
        }
    }

    @Override
    public void delete() {
        if (InstancedPasses.drawer() == this) InstancedPasses.set(null);
        shown = null;
        current = null;
        translucentDue = false;
        castersDue = false;
        for (List<SlotData<GrownBuffer>> each : List.of(slots, casterSlots)) {
            for (SlotData<GrownBuffer> slot : each) slot.buffers().forEach(GrownBuffer::free);
        }
        block.free();
    }
}
