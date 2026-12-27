// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.testing;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkAttachmentDescription;
import org.lwjgl.vulkan.VkAttachmentReference;
import org.lwjgl.vulkan.VkClearValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkFramebufferCreateInfo;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkPipelineColorBlendAttachmentState;
import org.lwjgl.vulkan.VkPipelineColorBlendStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDepthStencilStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineInputAssemblyStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineMultisampleStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRasterizationStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkPipelineVertexInputStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineViewportStateCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkRenderPassBeginInfo;
import org.lwjgl.vulkan.VkRenderPassCreateInfo;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkSubpassDependency;
import org.lwjgl.vulkan.VkSubpassDescription;
import org.lwjgl.vulkan.VkVertexInputAttributeDescription;
import org.lwjgl.vulkan.VkVertexInputBindingDescription;
import org.lwjgl.vulkan.VkViewport;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static net.chimera.testing.HeadlessVulkan.ok;
import static org.lwjgl.vulkan.VK10.*;

/**
 * A colour image and a depth image to draw into on a headless device, and the pipelines that do. The
 * viewport is turned over as VulkanMod's is, so clip space has y up; depth is kept where it is nearer or equal.
 */
public final class GpuDraw implements AutoCloseable {
    private final HeadlessVulkan.Device gpu;
    private final VkDevice device;
    private final int width;
    private final int height;
    private final List<Pipeline> pipelines = new ArrayList<>();
    private final List<Layer> layers = new ArrayList<>();
    private Consumer<VkPipelineRasterizationStateCreateInfo> rasterization = raster -> {};
    private int compare = VK_COMPARE_OP_LESS_OR_EQUAL;
    private boolean colourWrites = true;
    private int[] blendFactors = {VK_BLEND_FACTOR_SRC_ALPHA, VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA, VK_BLEND_FACTOR_ONE,
            VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA};
    public final GpuImage colour;
    private final GpuImage depth;
    private long renderPass;
    private long clearedLayerPass;
    private long keptLayerPass;
    private long framebuffer;
    private int pushBytes;
    private ByteBuffer geometry;

    public GpuDraw(HeadlessVulkan.Device gpu, int width, int height) {
        this(gpu, width, height, VK_FORMAT_R8G8B8A8_UNORM);
    }

    public GpuDraw(HeadlessVulkan.Device gpu, int width, int height, int format) {
        this.gpu = gpu;
        this.device = gpu.device();
        this.width = width;
        this.height = height;
        colour = new GpuImage(gpu, format, width, height,
                VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT, VK_IMAGE_ASPECT_COLOR_BIT,
                VK_IMAGE_ASPECT_COLOR_BIT);
        depth = new GpuImage(gpu, VK_FORMAT_D32_SFLOAT, width, height, VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT,
                VK_IMAGE_ASPECT_DEPTH_BIT, VK_IMAGE_ASPECT_DEPTH_BIT);
        renderPass = renderPass(VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_UNDEFINED,
                VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
        framebuffer = framebuffer(depth);
    }

    /** A pass that clears what begins undefined and keeps the rest, leaving the colour image to copy from. */
    private long renderPass(int colourBefore, int depthBefore, int depthAfter) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkAttachmentDescription.Buffer attachments = VkAttachmentDescription.calloc(2, stack);
            attachments.get(0).format(colour.format).samples(VK_SAMPLE_COUNT_1_BIT)
                    .loadOp(load(colourBefore)).storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                    .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE).stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                    .initialLayout(colourBefore).finalLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            attachments.get(1).format(VK_FORMAT_D32_SFLOAT).samples(VK_SAMPLE_COUNT_1_BIT)
                    .loadOp(load(depthBefore)).storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                    .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE).stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                    .initialLayout(depthBefore).finalLayout(depthAfter);
            VkSubpassDescription.Buffer subpass = VkSubpassDescription.calloc(1, stack)
                    .pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS).colorAttachmentCount(1)
                    .pColorAttachments(VkAttachmentReference.calloc(1, stack).attachment(0)
                            .layout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL))
                    .pDepthStencilAttachment(VkAttachmentReference.calloc(stack).attachment(1)
                            .layout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL));
            // what follows the pass, a copy out of the colour image or a read of the depth, waits for its writes
            VkSubpassDependency.Buffer after = VkSubpassDependency.calloc(1, stack).srcSubpass(0)
                    .dstSubpass(VK_SUBPASS_EXTERNAL).srcStageMask(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT
                            | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT)
                    .srcAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT)
                    .dstStageMask(VK_PIPELINE_STAGE_TRANSFER_BIT | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT)
                    .dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_SHADER_READ_BIT);
            LongBuffer handle = stack.mallocLong(1);
            ok(vkCreateRenderPass(device, VkRenderPassCreateInfo.calloc(stack).sType$Default()
                    .pAttachments(attachments).pSubpasses(subpass).pDependencies(after), null, handle));
            return handle.get(0);
        }
    }

    private static int load(int before) {
        return before == VK_IMAGE_LAYOUT_UNDEFINED ? VK_ATTACHMENT_LOAD_OP_CLEAR : VK_ATTACHMENT_LOAD_OP_LOAD;
    }

    private long framebuffer(GpuImage depth) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer handle = stack.mallocLong(1);
            ok(vkCreateFramebuffer(device, VkFramebufferCreateInfo.calloc(stack).sType$Default()
                    .renderPass(renderPass).pAttachments(stack.longs(colour.view, depth.view)).width(width)
                    .height(height).layers(1), null, handle));
            return handle.get(0);
        }
    }

    /** A depth image to draw against in place of the target's; other passes can sample it, or copy from it. */
    public final class Layer {
        public final GpuImage depth = new GpuImage(gpu, VK_FORMAT_D32_SFLOAT, width, height,
                VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT
                        | VK_IMAGE_USAGE_TRANSFER_SRC_BIT, VK_IMAGE_ASPECT_DEPTH_BIT, VK_IMAGE_ASPECT_DEPTH_BIT);
        private final long framebuffer = framebuffer(depth);
    }

    public Layer layer() {
        Layer layer = new Layer();
        layers.add(layer);
        return layer;
    }

    /**
     * Begins a pass over the colours drawn so far against {@code layer}'s depth, cleared to the far plane or as its
     * last pass left it. {@link #end} leaves the depth readable by shaders.
     */
    public void resume(MemoryStack stack, VkCommandBuffer command, Layer layer, boolean clear) {
        if (clearedLayerPass == 0) {
            clearedLayerPass = renderPass(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK_IMAGE_LAYOUT_UNDEFINED,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            keptLayerPass = renderPass(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        }
        // everything drawn before, colour and depth, is there for this pass
        vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0,
                VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_MEMORY_WRITE_BIT)
                        .dstAccessMask(VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT), null, null);
        VkClearValue.Buffer values = VkClearValue.calloc(2, stack);
        values.get(1).depthStencil().depth(1);
        vkCmdBeginRenderPass(command, VkRenderPassBeginInfo.calloc(stack).sType$Default()
                .renderPass(clear ? clearedLayerPass : keptLayerPass).framebuffer(layer.framebuffer)
                .renderArea(area -> area.extent().set(width, height)).pClearValues(values),
                VK_SUBPASS_CONTENTS_INLINE);
    }

    /** Pipelines made after this keep a fragment that {@code compare} passes, and its colour or its depth alone. */
    public void depthTest(int compare, boolean colourWrites) {
        this.compare = compare;
        this.colourWrites = colourWrites;
    }

    /** Pipelines made after this that blend do so by these factors: source and target colour, then their alpha. */
    public void blend(int... factors) {
        blendFactors = factors;
    }

    public int compare() {
        return compare;
    }

    /** Begins the pass with the colour image cleared to an opaque colour, lying at {@code depth}; 1 is farthest. */
    public void begin(MemoryStack stack, VkCommandBuffer command, float red, float green, float blue, float depth) {
        VkClearValue.Buffer clear = VkClearValue.calloc(2, stack);
        clear.get(0).color().float32(stack.floats(red, green, blue, 1));
        clear.get(1).depthStencil().depth(depth);
        vkCmdBeginRenderPass(command, VkRenderPassBeginInfo.calloc(stack).sType$Default().renderPass(renderPass)
                .framebuffer(framebuffer).renderArea(area -> area.extent().set(width, height))
                .pClearValues(clear), VK_SUBPASS_CONTENTS_INLINE);
    }

    /** Ends the pass, leaving the colour image in TRANSFER_SRC_OPTIMAL. */
    public void end(VkCommandBuffer command) {
        vkCmdEndRenderPass(command);
    }

    /**
     * A pipeline that draws triangle lists with back faces culled. Vertices come {@code stride} apart from one
     * buffer, attribute {@code i} in {@code formats[i]} at {@code offsets[i]}; {@code blend} mixes by source alpha
     * unless {@link #blend} says otherwise.
     * Its one descriptor set takes {@code types} in order.
     */
    /** Pipelines made after this take {@code extra} on their rasterization state, as a device extension may add. */
    public void rasterization(Consumer<VkPipelineRasterizationStateCreateInfo> extra) {
        rasterization = extra;
    }

    /** Pipelines made after this take this many bytes of push constants in their vertex stage. */
    public void pushConstants(int bytes) {
        pushBytes = bytes;
    }

    /** Pipelines made after this have this geometry stage, or none, on a device made with geometryShader. */
    public void geometry(ByteBuffer code) {
        geometry = code;
    }

    public Pipeline pipeline(ByteBuffer vertex, ByteBuffer fragment, int stride, int[] formats, int[] offsets,
            boolean blend, int... types) {
        Pipeline pipeline = new Pipeline(vertex, fragment, stride, formats, offsets, blend, types);
        pipelines.add(pipeline);
        return pipeline;
    }

    /** Closed with the {@link GpuDraw} that made it. */
    public final class Pipeline {
        public final GpuDescriptors descriptors;
        private long vertexShader;
        private long fragmentShader;
        private long geometryShader;
        private long layout;
        private long pipeline;

        private Pipeline(ByteBuffer vertex, ByteBuffer fragment, int stride, int[] formats, int[] offsets,
                boolean blend, int[] types) {
            descriptors = new GpuDescriptors(gpu, geometry == null
                    ? VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT : VK_SHADER_STAGE_ALL_GRAPHICS, types);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                LongBuffer handle = stack.mallocLong(1);
                vertexShader = module(stack, vertex, handle);
                fragmentShader = module(stack, fragment, handle);
                VkPipelineLayoutCreateInfo create = VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                        .pSetLayouts(stack.longs(descriptors.setLayout()));
                if (pushBytes > 0) {
                    create.pPushConstantRanges(VkPushConstantRange.calloc(1, stack)
                            .stageFlags(VK_SHADER_STAGE_VERTEX_BIT).size(pushBytes));
                }
                ok(vkCreatePipelineLayout(device, create, null, handle));
                layout = handle.get(0);
                VkPipelineShaderStageCreateInfo.Buffer stages =
                        VkPipelineShaderStageCreateInfo.calloc(geometry == null ? 2 : 3, stack);
                stages.get(0).sType$Default().stage(VK_SHADER_STAGE_VERTEX_BIT).module(vertexShader)
                        .pName(stack.UTF8("main"));
                stages.get(1).sType$Default().stage(VK_SHADER_STAGE_FRAGMENT_BIT).module(fragmentShader)
                        .pName(stack.UTF8("main"));
                if (geometry != null) {
                    geometryShader = module(stack, geometry, handle);
                    stages.get(2).sType$Default().stage(VK_SHADER_STAGE_GEOMETRY_BIT).module(geometryShader)
                            .pName(stack.UTF8("main"));
                }
                VkVertexInputAttributeDescription.Buffer attributes =
                        VkVertexInputAttributeDescription.calloc(formats.length, stack);
                for (int i = 0; i < formats.length; i++) {
                    attributes.get(i).location(i).binding(0).format(formats[i]).offset(offsets[i]);
                }
                // y up and depth from 0 to 1, as VulkanMod sets its viewport
                VkViewport.Buffer viewport = VkViewport.calloc(1, stack).x(0).y(height).width(width).height(-height)
                        .minDepth(0).maxDepth(1);
                VkRect2D.Buffer scissor = VkRect2D.calloc(1, stack);
                scissor.get(0).extent().set(width, height);
                VkPipelineColorBlendAttachmentState.Buffer blending =
                        VkPipelineColorBlendAttachmentState.calloc(1, stack).blendEnable(blend)
                                .srcColorBlendFactor(blendFactors[0]).dstColorBlendFactor(blendFactors[1])
                                .srcAlphaBlendFactor(blendFactors[2]).dstAlphaBlendFactor(blendFactors[3])
                                .colorBlendOp(VK_BLEND_OP_ADD).alphaBlendOp(VK_BLEND_OP_ADD)
                                .colorWriteMask(colourWrites ? VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT
                                        | VK_COLOR_COMPONENT_B_BIT | VK_COLOR_COMPONENT_A_BIT : 0);
                VkPipelineRasterizationStateCreateInfo raster = VkPipelineRasterizationStateCreateInfo.calloc(stack)
                        .sType$Default().polygonMode(VK_POLYGON_MODE_FILL).cullMode(VK_CULL_MODE_BACK_BIT)
                        .frontFace(VK_FRONT_FACE_COUNTER_CLOCKWISE).lineWidth(1);
                rasterization.accept(raster);
                VkGraphicsPipelineCreateInfo.Buffer info = VkGraphicsPipelineCreateInfo.calloc(1, stack)
                        .sType$Default().pStages(stages)
                        .pVertexInputState(VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default()
                                .pVertexBindingDescriptions(VkVertexInputBindingDescription.calloc(1, stack)
                                        .binding(0).stride(stride).inputRate(VK_VERTEX_INPUT_RATE_VERTEX))
                                .pVertexAttributeDescriptions(attributes))
                        .pInputAssemblyState(VkPipelineInputAssemblyStateCreateInfo.calloc(stack).sType$Default()
                                .topology(VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST))
                        .pViewportState(VkPipelineViewportStateCreateInfo.calloc(stack).sType$Default()
                                .pViewports(viewport).pScissors(scissor))
                        .pRasterizationState(raster)
                        .pMultisampleState(VkPipelineMultisampleStateCreateInfo.calloc(stack).sType$Default()
                                .rasterizationSamples(VK_SAMPLE_COUNT_1_BIT))
                        .pDepthStencilState(VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default()
                                .depthTestEnable(true).depthWriteEnable(true)
                                .depthCompareOp(compare))
                        .pColorBlendState(VkPipelineColorBlendStateCreateInfo.calloc(stack).sType$Default()
                                .pAttachments(blending))
                        .layout(layout).renderPass(renderPass);
                ok(vkCreateGraphicsPipelines(device, VK_NULL_HANDLE, info, null, handle));
                pipeline = handle.get(0);
            }
        }

        private long module(MemoryStack stack, ByteBuffer code, LongBuffer handle) {
            ok(vkCreateShaderModule(device, VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(code), null,
                    handle));
            return handle.get(0);
        }

        /**
         * Draws {@code instanceCount} instances of {@code indexCount} 32-bit indices from {@code firstIndex}, each
         * index offset by {@code vertexOffset}. {@code dynamicOffsets} place the set's dynamic buffers, in binding
         * order.
         */
        public void draw(MemoryStack stack, VkCommandBuffer command, HostBuffer vertices, HostBuffer indices,
                int indexCount, int instanceCount, int firstIndex, int vertexOffset, int firstInstance,
                int... dynamicOffsets) {
            vkCmdBindPipeline(command, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
            vkCmdBindDescriptorSets(command, VK_PIPELINE_BIND_POINT_GRAPHICS, layout, 0,
                    stack.longs(descriptors.set()), stack.ints(dynamicOffsets));
            vkCmdBindVertexBuffers(command, 0, stack.longs(vertices.buffer), stack.longs(0));
            vkCmdBindIndexBuffer(command, indices.buffer, 0, VK_INDEX_TYPE_UINT32);
            vkCmdDrawIndexed(command, indexCount, instanceCount, firstIndex, vertexOffset, firstInstance);
        }

        /** Draws {@code count} commands from {@code commands}, one at a time as multiDrawIndirect may be off. */
        public void drawIndirect(MemoryStack stack, VkCommandBuffer command, HostBuffer vertices, HostBuffer indices,
                HostBuffer commands, int first, int count) {
            vkCmdBindPipeline(command, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
            vkCmdBindDescriptorSets(command, VK_PIPELINE_BIND_POINT_GRAPHICS, layout, 0,
                    stack.longs(descriptors.set()), null);
            vkCmdBindVertexBuffers(command, 0, stack.longs(vertices.buffer), stack.longs(0));
            vkCmdBindIndexBuffer(command, indices.buffer, 0, VK_INDEX_TYPE_UINT32);
            for (int i = first; i < first + count; i++) {
                vkCmdDrawIndexedIndirect(command, commands.buffer, i * 20L, 1, 20);
            }
        }

        public void push(VkCommandBuffer command, float... values) {
            vkCmdPushConstants(command, layout, VK_SHADER_STAGE_VERTEX_BIT, 0, values);
        }

        private void close() {
            vkDestroyPipeline(device, pipeline, null);
            vkDestroyPipelineLayout(device, layout, null);
            vkDestroyShaderModule(device, fragmentShader, null);
            vkDestroyShaderModule(device, geometryShader, null);
            vkDestroyShaderModule(device, vertexShader, null);
            descriptors.close();
        }
    }

    @Override
    public void close() {
        pipelines.forEach(Pipeline::close);
        for (Layer layer : layers) {
            vkDestroyFramebuffer(device, layer.framebuffer, null);
            layer.depth.close();
        }
        vkDestroyFramebuffer(device, framebuffer, null);
        vkDestroyRenderPass(device, clearedLayerPass, null);
        vkDestroyRenderPass(device, keptLayerPass, null);
        vkDestroyRenderPass(device, renderPass, null);
        depth.close();
        colour.close();
    }
}
