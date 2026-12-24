// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import java.util.List;
import net.vulkanmod.compat.sable.veil.VeilProgramPipelines;
import net.vulkanmod.gl.GlFramebuffer;
import net.vulkanmod.gl.GlProgram;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.VRenderSystem;
import net.vulkanmod.vulkan.framebuffer.RenderPass;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.shader.Pipeline;
import net.vulkanmod.vulkan.shader.parser.LevititeShaderConverter;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.lwjgl.opengl.GL11;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;

/**
 * Raw OpenGL draws whose program works its vertices out by itself, as Veil draws anything full-screen. VulkanMod looks
 * for vertex attributes, finds none and drops the draw. Veil draws Minecraft's glowing outlines and the overlays of
 * water and of blocks around the camera this way too, so with Veil installed they were gone.
 */
public final class BareDraws {
    /** The program in use, for VulkanMod's lookups by Veil's shader object, of which a raw draw has none. */
    public record InUse(int program) {
    }

    private BareDraws() {
    }

    /** Whether it was such a draw, and so is done with. */
    public static boolean draw(int mode, int first, int count) {
        int topology = switch (mode) {
            case GL11.GL_TRIANGLES -> VK10.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
            case GL11.GL_TRIANGLE_STRIP -> VK10.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP;
            case GL11.GL_TRIANGLE_FAN -> VK10.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_FAN;
            default -> -1;
        };
        InUse program = new InUse(GlProgram.currentProgramId());
        LevititeShaderConverter.Result converted = GlProgram.convertedProgram(program.program);
        if (topology < 0 || converted == null || !converted.attributes().isEmpty()) return false;
        if (Renderer.skipRendering || !Renderer.isRecording()) return true;
        readySampled(program.program, converted);
        // a pipeline has to have a format; the program reads nothing of it
        GraphicsPipeline pipeline = VeilProgramPipelines.getPipeline(program, DefaultVertexFormat.POSITION);
        if (pipeline == null || !VeilProgramPipelines.prepareForDraw(program, pipeline)) return true;
        Renderer renderer = Renderer.getInstance();
        Pipeline previous = renderer.getBoundPipeline();
        int previousTopology = VRenderSystem.topology;
        try {
            VRenderSystem.topology = topology;
            GlFramebuffer.ensureDrawFramebufferRendering();
            renderer.bindGraphicsPipeline(pipeline);
            renderer.uploadAndBindUBOs(pipeline);
            VK10.vkCmdDraw(Renderer.getCommandBuffer(), count, 1, first, 0);
            Renderer.recordRasterWrite();
        } finally {
            VRenderSystem.topology = previousTopology;
            renderer.restoreGraphicsPipeline(previous);
        }
        return true;
    }

    /**
     * Readies pictures drawn this frame to be read. VulkanMod would do so in a submission of its own, which the GPU
     * gets before the draws that made them.
     */
    private static void readySampled(int program, LevititeShaderConverter.Result converted) {
        Renderer renderer = Renderer.getInstance();
        RenderPass pass = renderer.getBoundRenderPass();
        VulkanImage target = pass == null ? null : pass.getFramebuffer().getDepthAttachment();
        List<VulkanImage> drawn = converted.samplers().stream()
                .map(sampler -> VeilSamplers.image(program, sampler.name())).distinct()
                .filter(image -> image != null
                        && image.getCurrentLayout() != VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
                        // VulkanMod copies a depth that is being drawn to
                        && image != target).toList();
        if (drawn.isEmpty()) return;
        GlFramebuffer.BindingSnapshot bindings = GlFramebuffer.captureBindings();
        renderer.endRenderPass();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            for (VulkanImage image : drawn) image.readOnlyLayout(stack, Renderer.getCommandBuffer());
        }
        bindings.restore();
    }
}
