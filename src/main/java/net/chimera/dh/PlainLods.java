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
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_TRANSFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_VERTEX_SHADER_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_FRAGMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT;
import static org.lwjgl.vulkan.VK10.vkCmdPipelineBarrier;
import static org.lwjgl.vulkan.VK10.vkCmdSetScissor;
import static org.lwjgl.vulkan.VK10.vkCmdSetViewport;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.util.ArrayList;
import java.util.List;
import net.chimera.render.ChimeraRasterOrientation;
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
    /** Five seconds. */
    private static final int KEPT_TICKS = 100;
    private static final int ATLAS_UNIT = 0;
    private static final int LIGHT_UNIT = 2;
    private static final int STAGES = VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT;
    private static final int DEPTH_TESTS =
            VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
    private static final int ATTACHMENT_WRITES =
            VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;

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
    private int unusedTicks;
    private final LodOcclusion occlusion = new LodOcclusion();
    private final LodAntiAliasing smoothing = new LodAntiAliasing();
    private final LodFade fade = new LodFade();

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

    private static RenderPass pass(VulkanImage colour, boolean bottomUp) {
        return ChimeraRenderingPass.of(new int[]{colour.format}, VK_FORMAT_D32_SFLOAT, bottomUp);
    }

    /** Makes the pipelines, in each state that {@link #record} binds them in. */
    void prepare() {
        if (lods != null) return;
        lods = pipeline("lods", true);
        boxes = pipeline("boxes", false);
        VulkanImage colour = Renderer.getInstance().getMainPass().getColorAttachment();
        boolean bottomUp = ChimeraRasterOrientation.boundPassGlOriented();
        RenderPass pass = pass(colour, bottomUp);
        HostPipelineState state = HostPipelineState.capture();
        int compare = VRenderSystem.depthFun;
        try {
            setSolid();
            lods.getHandle(PipelineState.getCurrentPipelineState(pass));
            setBlended();
            lods.getHandle(PipelineState.getCurrentPipelineState(pass));
            boxes.getHandle(PipelineState.getCurrentPipelineState(pass));
            occlusion.prepare(colour.format, bottomUp);
            smoothing.prepare(colour.format, bottomUp);
            fade.prepare(colour.format, bottomUp);
        } finally {
            state.restore();
            VRenderSystem.depthFunc(compare);
        }
    }

    /** Draws the frame, and leaves VulkanMod's main pass open again. */
    void draw(Inputs inputs, LodFrameValues.View view, LodSettings settings) {
        prepare();
        unusedTicks = 0;
        Renderer renderer = Renderer.getInstance();
        MainPass world = renderer.getMainPass();
        VulkanImage colour = world.getColorAttachment();
        boolean smooth = inputs.frame.smooth && LodAntiAliasing.fits(colour);
        Slot slot = slot();
        slot.values.ensure(LodFrameValues.BYTES);
        LodFrameValues.write(slot.values.address(), smooth
                ? view.with(smoothing.next(view.clip(), colour.width, colour.height)) : view, settings,
                inputs.frame.fog);
        slot.origins.ensure(inputs.frame.originBytes());
        inputs.frame.writeOrigins(slot.origins.address());

        VkCommandBuffer commands = Renderer.getCommandBuffer();
        VulkanImage atlasBefore = VTextureSelector.getImage(ATLAS_UNIT);
        VulkanImage lightBefore = VTextureSelector.getImage(LIGHT_UNIT);
        HostPipelineState state = HostPipelineState.capture();
        int compare = VRenderSystem.depthFun;
        LightTexture light = Minecraft.getInstance().gameRenderer.lightTexture();
        // the image of a pack that failed, which still holds the world, has its rows as OpenGL does
        boolean bottomUp = ChimeraRasterOrientation.boundPassGlOriented();
        LodFrameValues.writePixel(slot.values.address() + LodFrameValues.PIXEL, colour.width, colour.height, bottomUp);
        GpuTimer.push("distant horizons");
        renderer.endRenderPass(commands);
        try {
            bindLight(light);
            VTextureSelector.bindTexture(ATLAS_UNIT, inputs.atlas);
            boolean occluded = inputs.frame.occluded();
            window(inputs, colour, bottomUp, true, () -> {
                recordFirst(inputs, slot);
                if (!occluded) recordLast(inputs, slot);
            });
            if (occluded) {
                GpuTimer.push("distant horizons", "occlusion");
                occlusion.draw(colour, depth, slot.values.buffer(), bottomUp);
                GpuTimer.pop("distant horizons", "occlusion");
                window(inputs, colour, bottomUp, false, () -> recordLast(inputs, slot));
            } else {
                occlusion.rest();
            }
            if (smooth) {
                GpuTimer.push("distant horizons", "smoothing");
                smoothing.draw(colour, depth, view.clip(), inputs.frame.camera(), bottomUp);
                GpuTimer.pop("distant horizons", "smoothing");
            } else {
                smoothing.rest();
            }
            fade.keep(colour, view, new LodFade.Kind(settings.lodsOnly().getValue(), smooth), bottomUp);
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

    private void window(Inputs inputs, VulkanImage colour, boolean bottomUp, boolean first, Runnable draws) {
        VkCommandBuffer commands = Renderer.getCommandBuffer();
        Renderer renderer = Renderer.getInstance();
        begin(commands, colour, inputs.atlas, bottomUp, first);
        renderer.setBoundRenderPass(pass(colour, bottomUp));
        try {
            draws.run();
        } finally {
            vkCmdEndRenderingKHR(commands);
            renderer.setBoundRenderPass(null);
            renderer.setBoundFramebuffer(null);
        }
    }

    /** Opens a window over the world's image, the {@code first} with the LODs' depth cleared to the far plane: 0. */
    private void begin(VkCommandBuffer commands, VulkanImage colour, VulkanImage atlas, boolean bottomUp,
                       boolean first) {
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
            open(stack, commands, colour, depthAttachment(stack, first), bottomUp);
        }
    }

    /** Begins rendering over the whole of {@code colour}. */
    static void open(MemoryStack stack, VkCommandBuffer commands, VulkanImage colour,
                     VkRenderingAttachmentInfo depth, boolean bottomUp) {
        VkRect2D.Buffer area = VkRect2D.calloc(1, stack);
        area.extent().set(colour.width, colour.height);
        vkCmdBeginRenderingKHR(commands, VkRenderingInfo.calloc(stack).sType$Default().renderArea(area.get(0))
                .layerCount(1).pColorAttachments(colourAttachment(stack, colour)).pDepthAttachment(depth));
        // set raw, as the main target's own viewport comes back when it is bound again
        vkCmdSetViewport(commands, 0, VkViewport.calloc(1, stack).y(bottomUp ? 0 : colour.height)
                .width(colour.width).height(bottomUp ? colour.height : -colour.height).maxDepth(1));
        vkCmdSetScissor(commands, 0, area);
    }

    private static VkRenderingAttachmentInfo.Buffer colourAttachment(MemoryStack stack, VulkanImage colour) {
        VkRenderingAttachmentInfo.Buffer attachment = VkRenderingAttachmentInfo.calloc(1, stack);
        attachment.get(0).sType$Default().imageView(colour.getImageView())
                .imageLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL).loadOp(VK_ATTACHMENT_LOAD_OP_LOAD)
                .storeOp(VK_ATTACHMENT_STORE_OP_STORE);
        return attachment;
    }

    private VkRenderingAttachmentInfo depthAttachment(MemoryStack stack, boolean clear) {
        return VkRenderingAttachmentInfo.calloc(stack).sType$Default().imageView(depth.getImageView())
                .imageLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL)
                .loadOp(clear ? VK_ATTACHMENT_LOAD_OP_CLEAR : VK_ATTACHMENT_LOAD_OP_LOAD)
                .storeOp(VK_ATTACHMENT_STORE_OP_STORE).clearValue(VkClearValue.calloc(stack));
    }

    /** What was drawn into attachments so far is there for what draws into them next. */
    static void attachmentsAgain(MemoryStack stack, VkCommandBuffer commands) {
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

    private void recordFirst(Inputs inputs, Slot slot) {
        record(inputs, slot, inputs.frame.solid, inputs.frame.boxes);
    }

    private void recordLast(Inputs inputs, Slot slot) {
        record(inputs, slot, inputs.frame.lateSolid, inputs.frame.lateBoxes);
        inputs.frame.water.farToNear(sink(lods, inputs, slot, 1));
    }

    /** Leaves blending on. */
    private void record(Inputs inputs, Slot slot, LodDraws solids, LodDraws boxGroups) {
        setSolid();
        solids.byPage(sink(lods, inputs, slot, 1));
        setBlended();
        boxGroups.byPage(sink(boxes, inputs, slot, LodFrame.QUADS_PER_BOX));
    }

    private static LodSink sink(GraphicsPipeline pipeline, Inputs inputs, Slot slot, int quads) {
        List<UBO> buffers = pipeline.getBuffers();
        buffers.get(0).setUniformBuffer(slot.values.buffer());
        return new LodSink(pipeline, buffers.subList(1, buffers.size()), inputs.models, slot.origins, quads);
    }

    private Slot slot() {
        int index = Renderer.getCurrentFrame();
        while (slots.size() <= index) slots.add(new Slot());
        return slots.get(index);
    }

    /** A frame begins, whose LODs may not draw. */
    void beginFrame() {
        smoothing.beginFrame();
        fade.beginFrame();
    }

    /** Distant Horizons wants what the game drew so far faded into the frame's LODs. */
    void fade() {
        prepare();
        fade.draw(depth);
    }

    /** Once a client tick: gives the images back once LODs have been switched off for a while, or at once. */
    void tick(boolean idle) {
        if (idle || ++unusedTicks >= KEPT_TICKS) rest();
    }

    /** Gives the images back; the next draw makes others. */
    void rest() {
        if (depth != null) depth.free();
        depth = null;
        occlusion.rest();
        smoothing.rest();
        fade.rest();
    }
}
