// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import static org.lwjgl.vulkan.KHRDynamicRendering.vkCmdBeginRenderingKHR;
import static org.lwjgl.vulkan.KHRDynamicRendering.vkCmdEndRenderingKHR;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_COLOR_ATTACHMENT_READ_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_SHADER_READ_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_TRANSFER_WRITE_BIT;
import static org.lwjgl.vulkan.VK10.VK_ATTACHMENT_LOAD_OP_CLEAR;
import static org.lwjgl.vulkan.VK10.VK_ATTACHMENT_LOAD_OP_LOAD;
import static org.lwjgl.vulkan.VK10.VK_ATTACHMENT_STORE_OP_STORE;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_D32_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_SAMPLED_BIT;
import static org.lwjgl.vulkan.VK10.VK_INDEX_TYPE_UINT16;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_TRANSFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_VERTEX_SHADER_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_FRAGMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT;
import static org.lwjgl.vulkan.VK10.vkCmdBindIndexBuffer;
import static org.lwjgl.vulkan.VK10.vkCmdDrawIndexed;
import static org.lwjgl.vulkan.VK10.vkCmdPipelineBarrier;
import static org.lwjgl.vulkan.VK10.vkCmdSetScissor;
import static org.lwjgl.vulkan.VK10.vkCmdSetViewport;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.util.ArrayList;
import java.util.List;
import net.chimera.render.ChimeraRenderingPass;
import net.chimera.render.ChimeraTextures;
import net.chimera.render.GpuTimer;
import net.chimera.render.GrownBuffer;
import net.chimera.render.HostPipelineState;
import net.chimera.render.ImageLayoutBatch;
import net.chimera.render.shader.HostPipelineLayout;
import net.chimera.shaderpack.PackDescriptorLayout;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.vulkanmod.render.vertex.CustomVertexFormat;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.VRenderSystem;
import net.vulkanmod.vulkan.framebuffer.RenderPass;
import net.vulkanmod.vulkan.pass.MainPass;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.shader.PipelineState;
import net.vulkanmod.vulkan.shader.descriptor.UBO;
import net.vulkanmod.vulkan.texture.VTextureSelector;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkClearValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkRenderingAttachmentInfo;
import org.lwjgl.vulkan.VkRenderingInfo;
import org.lwjgl.vulkan.VkViewport;

/**
 * Draws LODs without a shader pack: into the world's image right after the sky, against a depth image of their own.
 * The world's depth stays clear, so the game's own terrain always covers them.
 */
final class PlainLods {
    private static final int ATLAS_UNIT = 0;
    private static final int LIGHT_UNIT = 2;
    private static final int STAGES = VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT;
    private static final int DEPTH_TESTS =
            VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
    private static final int ATTACHMENT_WRITES =
            VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
    private static final int INDICES_PER_QUAD = 6;
    private static final int VERTICES_PER_QUAD = 4;

    /** What the shaders read, and what the CPU writes for one frame under way. */
    record Inputs(LodFrame frame, GrownBuffer models, VulkanImage atlas) {}

    private static final class Slot {
        final GrownBuffer values = new GrownBuffer(false);
        final GrownBuffer origins = new GrownBuffer(false);
    }

    private final List<Slot> slots = new ArrayList<>();
    private GraphicsPipeline lods;
    private GraphicsPipeline boxes;
    private VulkanImage depth;

    private static GraphicsPipeline pipeline(String name, boolean textured) {
        List<PackDescriptorLayout.ImageSlot> images = new ArrayList<>();
        images.add(new PackDescriptorLayout.ImageSlot(4, "sampler2D", "lightMap", LIGHT_UNIT));
        if (textured) images.add(new PackDescriptorLayout.ImageSlot(5, "sampler2D", "atlas", ATLAS_UNIT));
        List<PackDescriptorLayout.StorageBuffer> storage = new ArrayList<>();
        // no pack buffer has a negative index
        for (int i = 1; i <= 3; i++) {
            storage.add(new PackDescriptorLayout.StorageBuffer(i, VK_SHADER_STAGE_VERTEX_BIT, 0, -i));
        }
        PackDescriptorLayout layout = new PackDescriptorLayout(List.of(
                new PackDescriptorLayout.UniformBlock(0, STAGES, LodFrameValues.BYTES, List.of())), storage, images,
                null);
        return HostPipelineLayout.create("chimera_dh/" + name, CustomVertexFormat.NONE, layout,
                LodShaders.source(name + ".vsh"), LodShaders.source(name + ".fsh"),
                HostPipelineLayout.UniformSource.HOST_ONLY, false);
    }

    private static RenderPass pass(VulkanImage colour) {
        return ChimeraRenderingPass.of(new int[]{colour.format}, VK_FORMAT_D32_SFLOAT, false);
    }

    /** Makes the pipelines, in each state that {@link #record} binds them in. */
    void prepare() {
        if (lods != null) return;
        lods = pipeline("lods", true);
        boxes = pipeline("boxes", false);
        RenderPass pass = pass(Renderer.getInstance().getMainPass().getColorAttachment());
        HostPipelineState state = HostPipelineState.capture();
        int compare = VRenderSystem.depthFun;
        try {
            setSolid();
            lods.getHandle(PipelineState.getCurrentPipelineState(pass));
            setBlended();
            lods.getHandle(PipelineState.getCurrentPipelineState(pass));
            boxes.getHandle(PipelineState.getCurrentPipelineState(pass));
        } finally {
            state.restore();
            VRenderSystem.depthFunc(compare);
        }
    }

    /** Draws the frame, and leaves VulkanMod's main pass open again. */
    void draw(Inputs inputs, LodFrameValues.View view, LodSettings settings) {
        prepare();
        Slot slot = slot();
        slot.values.ensure(LodFrameValues.BYTES);
        LodFrameValues.write(slot.values.address(), view, settings, inputs.frame.fog);
        slot.origins.ensure(inputs.frame.originBytes());
        inputs.frame.writeOrigins(slot.origins.address());

        Renderer renderer = Renderer.getInstance();
        MainPass world = renderer.getMainPass();
        VulkanImage colour = world.getColorAttachment();
        VkCommandBuffer commands = Renderer.getCommandBuffer();
        VulkanImage atlasBefore = VTextureSelector.getImage(ATLAS_UNIT);
        VulkanImage lightBefore = VTextureSelector.getImage(LIGHT_UNIT);
        HostPipelineState state = HostPipelineState.capture();
        int compare = VRenderSystem.depthFun;
        LightTexture light = Minecraft.getInstance().gameRenderer.lightTexture();
        GpuTimer.push("distant horizons");
        renderer.endRenderPass(commands);
        try {
            bindLight(light);
            VTextureSelector.bindTexture(ATLAS_UNIT, inputs.atlas);
            begin(commands, colour, inputs.atlas);
            renderer.setBoundRenderPass(pass(colour));
            try {
                record(commands, inputs, slot);
            } finally {
                vkCmdEndRenderingKHR(commands);
                renderer.setBoundRenderPass(null);
                renderer.setBoundFramebuffer(null);
            }
        } finally {
            state.restore();
            VRenderSystem.depthFunc(compare);
            light.turnOffLightLayer();
            VTextureSelector.bindTexture(ATLAS_UNIT, atlasBefore);
            VTextureSelector.bindTexture(LIGHT_UNIT, lightBefore);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                attachmentsAgain(stack, commands);
            }
            world.rebindMainTarget();
            GpuTimer.pop("distant horizons");
        }
    }

    private static void bindLight(LightTexture light) {
        RenderSystem.activeTexture(GL13.GL_TEXTURE0);
        light.turnOnLightLayer();
        VTextureSelector.bindTexture(LIGHT_UNIT, ChimeraTextures.imageOrWhite(RenderSystem.getShaderTexture(2)));
    }

    /** Opens a window over the world's image with the LODs' depth cleared to the far plane, which is 0. */
    private void begin(VkCommandBuffer commands, VulkanImage colour, VulkanImage atlas) {
        if (depth == null || depth.width != colour.width || depth.height != colour.height) {
            rest();
            depth = VulkanImage.createDepthImage(VK_FORMAT_D32_SFLOAT, colour.width, colour.height,
                    VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT, false, true);
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // LODs and models copied for this frame
            vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_VERTEX_SHADER_BIT, 0,
                    VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                            .dstAccessMask(VK_ACCESS_SHADER_READ_BIT), null, null);
            attachmentsAgain(stack, commands);
            new ImageLayoutBatch(stack, 4).add(colour, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                    .add(depth, VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL)
                    .add(atlas, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    .add(VTextureSelector.getImage(LIGHT_UNIT), VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    .record(commands);
            VkRect2D.Buffer area = VkRect2D.calloc(1, stack);
            area.extent().set(colour.width, colour.height);
            vkCmdBeginRenderingKHR(commands, VkRenderingInfo.calloc(stack).sType$Default().renderArea(area.get(0))
                    .layerCount(1).pColorAttachments(colourAttachment(stack, colour))
                    .pDepthAttachment(depthAttachment(stack)));
            // set raw, as the main target's own viewport comes back when it is bound again
            vkCmdSetViewport(commands, 0, VkViewport.calloc(1, stack).y(colour.height).width(colour.width)
                    .height(-colour.height).maxDepth(1));
            vkCmdSetScissor(commands, 0, area);
        }
    }

    private static VkRenderingAttachmentInfo.Buffer colourAttachment(MemoryStack stack, VulkanImage colour) {
        VkRenderingAttachmentInfo.Buffer attachment = VkRenderingAttachmentInfo.calloc(1, stack);
        attachment.get(0).sType$Default().imageView(colour.getImageView())
                .imageLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL).loadOp(VK_ATTACHMENT_LOAD_OP_LOAD)
                .storeOp(VK_ATTACHMENT_STORE_OP_STORE);
        return attachment;
    }

    private VkRenderingAttachmentInfo depthAttachment(MemoryStack stack) {
        return VkRenderingAttachmentInfo.calloc(stack).sType$Default().imageView(depth.getImageView())
                .imageLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL).loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR)
                .storeOp(VK_ATTACHMENT_STORE_OP_STORE).clearValue(VkClearValue.calloc(stack));
    }

    /** What was drawn into attachments so far is there for what draws into them next. */
    private static void attachmentsAgain(MemoryStack stack, VkCommandBuffer commands) {
        vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | DEPTH_TESTS,
                VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | DEPTH_TESTS, 0,
                VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(ATTACHMENT_WRITES)
                        .dstAccessMask(ATTACHMENT_WRITES | VK_ACCESS_COLOR_ATTACHMENT_READ_BIT
                                | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT), null, null);
    }

    private static void setSolid() {
        VRenderSystem.setPrimitiveTopology(VertexFormat.Mode.TRIANGLES);
        VRenderSystem.setPolygonModeGL(GL11.GL_FILL);
        VRenderSystem.enableCull();
        VRenderSystem.enableDepthTest();
        VRenderSystem.depthFunc(GL11.GL_GREATER);
        VRenderSystem.depthMask(true);
        VRenderSystem.colorMask(true, true, true, true);
        VRenderSystem.disableBlend();
    }

    private static void setBlended() {
        VRenderSystem.enableBlend();
        VRenderSystem.blendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE,
                GL11.GL_ONE_MINUS_SRC_ALPHA);
    }

    private void record(VkCommandBuffer commands, Inputs inputs, Slot slot) {
        setSolid();
        vkCmdBindIndexBuffer(commands, Renderer.getDrawer().getQuadsIndexBuffer().getIndexBuffer().getId(), 0,
                VK_INDEX_TYPE_UINT16);
        LodFrame frame = inputs.frame;
        frame.solid.byPage(sink(commands, lods, inputs, slot, 1));
        setBlended();
        frame.boxes.byPage(sink(commands, boxes, inputs, slot, LodFrame.QUADS_PER_BOX));
        frame.water.farToNear(sink(commands, lods, inputs, slot, 1));
    }

    private static LodDraws.Sink sink(VkCommandBuffer commands, GraphicsPipeline pipeline, Inputs inputs, Slot slot,
                                      int quads) {
        return new LodDraws.Sink() {
            private boolean bound;

            @Override
            public void page(LodPages.Page page) {
                Renderer renderer = Renderer.getInstance();
                if (!bound) renderer.bindGraphicsPipeline(pipeline);
                bound = true;
                List<UBO> buffers = pipeline.getBuffers();
                buffers.get(0).setUniformBuffer(slot.values.buffer());
                buffers.get(1).setUniformBuffer(((LodMemory.BufferPage) page).buffer);
                buffers.get(2).setUniformBuffer(inputs.models.buffer());
                buffers.get(3).setUniformBuffer(slot.origins.buffer());
                renderer.uploadAndBindUBOs(pipeline);
            }

            @Override
            public void draw(int first, int count, int section) {
                vkCmdDrawIndexed(commands, count * quads * INDICES_PER_QUAD, 1, 0,
                        first * quads * VERTICES_PER_QUAD, section);
            }
        };
    }

    private Slot slot() {
        int index = Renderer.getCurrentFrame();
        while (slots.size() <= index) slots.add(new Slot());
        return slots.get(index);
    }

    /** Gives the depth image back; the next draw makes another. */
    void rest() {
        if (depth != null) depth.free();
        depth = null;
    }
}
