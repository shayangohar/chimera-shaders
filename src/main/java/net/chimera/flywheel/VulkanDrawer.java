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
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.vulkanmod.gl.GlTexture;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.VRenderSystem;
import net.vulkanmod.vulkan.texture.VTextureSelector;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * Draws an engine's instances into VulkanMod's pass when no shader pack is loaded, with Flywheel's own material
 * shaders. Pipelines and their state are VulkanMod's; the mesh binds and the instanced draws are recorded raw,
 * since VulkanMod's own draw helpers draw one instance.
 */
final class VulkanDrawer implements FlywheelEngine.Drawer {
    private final UniformBlock block = new UniformBlock();
    private final GameUniforms uniforms = new GameUniforms(block);
    /** Empty light data until moving structures bring their own; shared by every frame slot. */
    private final GrownBuffer noLight = new GrownBuffer();
    /** The size of an empty light table: its first node, holding no sections. */
    private static final int NO_LIGHT_BYTES = 2 * Integer.BYTES;
    private final List<SlotData<GrownBuffer>> slots = new ArrayList<>();

    @Override
    public void draw(FlywheelEngine.Frame frame) {
        if (FlywheelBackend.packLoaded()) {
            // a pack arrived without reloading the level: step aside until Flywheel has chosen again
            FlywheelBackend.reloadLevel(false);
            return;
        }
        // every frame, so the next one's "previous frame" values are this one's
        uniforms.write(frame.context(), frame.renderOrigin());
        if (frame.draws().isEmpty()) return;
        SlotData<GrownBuffer> slot = slot(Renderer.getCurrentFrame());
        slot.sync(block, frame.instancers(), frame.embeddings());
        // an empty table: the buffer's memory may have been used before
        if (noLight.ensure(NO_LIGHT_BYTES)) MemoryUtil.memSet(noLight.address(), 0, NO_LIGHT_BYTES);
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
            VkCommandBuffer commands = Renderer.getCommandBuffer();
            VK10.vkCmdBindVertexBuffers(commands, 0, stack.longs(slot.vertices.buffer().getId()), stack.longs(0));
            VK10.vkCmdBindIndexBuffer(commands, slot.indices.buffer().getId(), 0, VK10.VK_INDEX_TYPE_UINT32);
            // as Flywheel orders them: everything else first, then what asked for order-independent blending
            record(commands, slot, frame.draws(), false);
            record(commands, slot, frame.draws(), true);
        } finally {
            MaterialState.reset();
            game.overlayTexture().teardownOverlayColor();
            game.lightTexture().turnOffLightLayer();
        }
    }

    private void record(VkCommandBuffer commands, SlotData<GrownBuffer> slot, List<InstancedDraw> draws,
                        boolean unordered) {
        Renderer renderer = Renderer.getInstance();
        for (InstancedDraw draw : draws) {
            Material material = draw.material;
            if (unordered != (material.transparency() == Transparency.ORDER_INDEPENDENT)) continue;
            if (!draw.mesh.drawable()) continue;
            Programs.Program program = Programs.get(draw.program());
            program.attach(slot, noLight);
            MaterialState.apply(material);
            AbstractTexture texture = Minecraft.getInstance().getTextureManager().getTexture(material.texture());
            texture.setFilter(material.blur(), material.mipmap());
            VTextureSelector.bindTexture(Programs.DIFFUSE_UNIT, image(texture.getId()));
            draw.writeUniform(Programs.DRAW.ptr);
            renderer.bindGraphicsPipeline(program.pipeline());
            renderer.uploadAndBindUBOs(program.pipeline());
            VK10.vkCmdDrawIndexed(commands, draw.mesh.mesh.indexCount(), draw.instancer.packedCount(),
                    draw.mesh.firstIndex(), draw.mesh.baseVertex(), 0);
            Renderer.recordRasterWrite();
        }
    }

    /** The image behind one of the game's texture ids; white where the game has none yet. */
    private static VulkanImage image(int textureId) {
        GlTexture texture = GlTexture.getTexture(textureId);
        VulkanImage image = texture == null ? null : texture.getVulkanImage();
        return image == null ? VTextureSelector.getWhiteTexture() : image;
    }

    private SlotData<GrownBuffer> slot(int frame) {
        while (slots.size() <= frame) {
            slots.add(new SlotData<>(new GrownBuffer(), new GrownBuffer(), new GrownBuffer(), new GrownBuffer(),
                    new GrownBuffer()));
        }
        return slots.get(frame);
    }

    @Override
    public void drawCrumbling(FlywheelEngine.Frame frame, List<Engine.CrumblingBlock> blocks) {
    }

    @Override
    public void delete() {
        for (SlotData<GrownBuffer> slot : slots) {
            List.of(slot.uniforms, slot.instances, slot.embeddings, slot.vertices, slot.indices)
                    .forEach(GrownBuffer::free);
        }
        noLight.free();
        block.free();
    }
}
