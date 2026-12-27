// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import static org.lwjgl.vulkan.KHRDynamicRendering.vkCmdEndRenderingKHR;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_FRAGMENT_BIT;
import static org.lwjgl.vulkan.VK10.vkCmdDraw;

import com.mojang.blaze3d.vertex.VertexFormat;
import java.util.ArrayList;
import java.util.List;
import net.chimera.render.ChimeraRenderingPass;
import net.chimera.render.HostPipelineState;
import net.chimera.render.ImageLayoutBatch;
import net.chimera.render.shader.HostPipelineLayout;
import net.chimera.shaderpack.PackDescriptorLayout;
import net.vulkanmod.render.vertex.CustomVertexFormat;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.VRenderSystem;
import net.vulkanmod.vulkan.memory.UniformBuffer;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.shader.PipelineState;
import net.vulkanmod.vulkan.texture.VTextureSelector;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.lwjgl.opengl.GL11;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * One of the LODs' fragment shaders, run for each pixel of an image. It reads a uniform block at binding 0 and images
 * at the bindings after it. Leaves VulkanMod's pipeline state changed, and no render pass open.
 */
final class ScreenPass {
    /** What becomes of the colours that are there; their alpha stays. */
    enum Blend {
        /** Alpha goes too. */
        REPLACE,
        /** The result lies over them by its alpha. */
        OVER,
        /** The result's alpha is what is left of them. */
        DARKEN
    }

    /** Beyond the units that LODs and most of the game draw with. */
    private static final int FIRST_UNIT = 3;

    private final String shader;
    private final int uniformBytes;
    private final Blend blend;
    private final List<String> samplers;
    private GraphicsPipeline pipeline;

    /** @param samplers the images' GLSL types */
    ScreenPass(String shader, int uniformBytes, Blend blend, String... samplers) {
        this.shader = shader;
        this.uniformBytes = uniformBytes;
        this.blend = blend;
        this.samplers = List.of(samplers);
    }

    private GraphicsPipeline pipeline() {
        if (pipeline != null) return pipeline;
        List<PackDescriptorLayout.ImageSlot> images = new ArrayList<>();
        for (int i = 0; i < samplers.size(); i++) {
            images.add(new PackDescriptorLayout.ImageSlot(i + 1, samplers.get(i), "image" + i, FIRST_UNIT + i));
        }
        PackDescriptorLayout layout = new PackDescriptorLayout(List.of(
                new PackDescriptorLayout.UniformBlock(0, VK_SHADER_STAGE_FRAGMENT_BIT, uniformBytes, List.of())),
                List.of(), images, null);
        pipeline = HostPipelineLayout.create("chimera_dh/" + shader, CustomVertexFormat.NONE, layout,
                LodShaders.source("screen.vsh"), LodShaders.source(shader + ".fsh"),
                HostPipelineLayout.UniformSource.HOST_ONLY, false);
        return pipeline;
    }

    private static ChimeraRenderingPass window(int format, boolean bottomUp) {
        return ChimeraRenderingPass.of(new int[]{format}, 0, bottomUp);
    }

    private void setState() {
        HostPipelineState.prepareFullscreen();
        VRenderSystem.setPrimitiveTopology(VertexFormat.Mode.TRIANGLES);
        VRenderSystem.setPolygonModeGL(GL11.GL_FILL);
        if (blend == Blend.REPLACE) return;
        VRenderSystem.enableBlend();
        // past the game's own record of its blending, which HostPipelineState doesn't restore
        boolean over = blend == Blend.OVER;
        PipelineState.blendInfo.setBlendFuncSeparate(over ? GL11.GL_SRC_ALPHA : GL11.GL_ZERO,
                over ? GL11.GL_ONE_MINUS_SRC_ALPHA : GL11.GL_SRC_ALPHA, GL11.GL_ZERO, GL11.GL_ONE);
    }

    /** Makes what {@link #draw} needs for an image of {@code format}. */
    void prepare(int format, boolean bottomUp) {
        setState();
        pipeline().getHandle(PipelineState.getCurrentPipelineState(window(format, bottomUp)));
    }

    /**
     * Draws over {@code target}, with no render pass open.
     *
     * @param bottomUp whether the images have their rows as OpenGL does
     * @param read whose size may differ from the target's
     */
    void draw(VulkanImage target, boolean bottomUp, UniformBuffer uniforms, VulkanImage... read) {
        Renderer renderer = Renderer.getInstance();
        VkCommandBuffer commands = Renderer.getCommandBuffer();
        VTextureSelector.BindingSnapshot bound =
                VTextureSelector.captureBindings((1L << read.length) - 1 << FIRST_UNIT);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ImageLayoutBatch layouts = new ImageLayoutBatch(stack, read.length + 1);
            layouts.add(target, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            for (int i = 0; i < read.length; i++) {
                layouts.add(read[i], VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                VTextureSelector.bindTexture(FIRST_UNIT + i, read[i]);
            }
            layouts.record(commands);
            PlainLods.attachmentsAgain(stack, commands);
            PlainLods.open(stack, commands, target, null, bottomUp);
            renderer.setBoundRenderPass(window(target.format, bottomUp));
            try {
                setState();
                GraphicsPipeline drawn = pipeline();
                renderer.bindGraphicsPipeline(drawn);
                drawn.getBuffers().get(0).setUniformBuffer(uniforms);
                renderer.uploadAndBindUBOs(drawn);
                vkCmdDraw(commands, 3, 1, 0, 0);
            } finally {
                vkCmdEndRenderingKHR(commands);
                renderer.setBoundRenderPass(null);
                renderer.setBoundFramebuffer(null);
            }
        } finally {
            bound.restore();
        }
    }
}
