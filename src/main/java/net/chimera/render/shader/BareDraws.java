// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.vulkanmod.compat.sable.veil.VeilProgramPipelines;
import net.vulkanmod.gl.GlFramebuffer;
import net.vulkanmod.gl.GlProgram;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.VRenderSystem;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.shader.Pipeline;
import net.vulkanmod.vulkan.shader.parser.LevititeShaderConverter;
import org.lwjgl.opengl.GL11;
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
}
