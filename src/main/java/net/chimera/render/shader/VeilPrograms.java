// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import com.mojang.blaze3d.vertex.VertexFormat;
import foundry.veil.api.client.render.VeilRenderBridge;
import net.chimera.shaderpack.GlslInterfaceScanner;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import net.vulkanmod.compat.sable.veil.VeilShaderProgramAccess;
import net.vulkanmod.gl.GlProgram;
import net.vulkanmod.gl.GlProgram.LinkedProgram;
import net.vulkanmod.gl.GlProgram.ShaderSource;
import net.vulkanmod.vulkan.shader.parser.LevititeShaderConverter;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL20;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The shader programs other mods bring through Veil, which VulkanMod converts for Vulkan. It refuses some that OpenGL
 * takes, throws when a vertex buffer is drawn with one it refused, and leaves most values of the others unset.
 */
public final class VeilPrograms {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    /** Those already logged. Render thread only. */
    private static final Set<String> LEFT_OUT = new HashSet<>();

    private VeilPrograms() {}

    /**
     * {@code program} without the vertex outputs its fragment stage does not declare: OpenGL ignores them, but the
     * converter refuses the program. One Chimera cannot read, or with more stages, comes back as it is.
     */
    public static LinkedProgram withoutUnreadOutputs(LinkedProgram program) {
        if (program == null || program.shaders().size() != 2) return program;
        ShaderSource vertex = stage(program, GL20.GL_VERTEX_SHADER);
        ShaderSource fragment = stage(program, GL20.GL_FRAGMENT_SHADER);
        if (vertex == null || fragment == null) return program;
        var read = GlslInterfaceScanner.scan(fragment.source(), GlslInterfaceScanner.Stage.FRAGMENT);
        if (!read.deviations().isEmpty()) return program;
        String source;
        try {
            // the stage may still write one, so it stays as a plain variable
            source = GlslInterfaceScanner.rewrite(vertex.source(), GlslInterfaceScanner.Stage.VERTEX, declared ->
                    declared.output() && read.input(declared.name()) == null
                            ? declared.type() + " " + declared.declarator() + ";" : null);
        } catch (IllegalArgumentException unreadable) {
            return program;
        }
        if (source.equals(vertex.source())) return program;
        ShaderSource kept = new ShaderSource(vertex.shaderId(), vertex.type(), source, vertex.compiled());
        return new LinkedProgram(program.generation(), List.of(kept, fragment), program.attributeBindings());
    }

    private static ShaderSource stage(LinkedProgram program, int type) {
        for (ShaderSource shader : program.shaders()) {
            if (shader.type() == type && shader.source() != null) return shader;
        }
        return null;
    }

    /** Whether a vertex buffer can be drawn with {@code shader}; a Veil program that cannot is logged once. */
    public static boolean drawable(ShaderInstance shader) {
        if (!VeilShaderProgramAccess.isWrapper(shader)) return true;
        int program = VeilShaderProgramAccess.programId(shader);
        // VBO.saveMatrices reads both, and one that did not convert has neither
        if (GlProgram.uniformBuffer(program, "ModelViewMat") != null
                && GlProgram.uniformBuffer(program, "ProjMat") != null) return true;
        String name = Veil.name(shader);
        if (LEFT_OUT.add(name)) {
            LOGGER.warn("[chimera] leaving out draws with {}: {}", name, refusal(GlProgram.linkedProgram(program)));
        }
        return false;
    }

    /**
     * Gives {@code shader} what Minecraft gives every draw: its colour, fog, light directions, textures and more.
     * VulkanMod sets a Veil program's two matrices only, so the rest stayed at zero and it drew black.
     */
    public static void setDefaults(ShaderInstance shader, VertexFormat.Mode mode, Matrix4f modelView,
                                   Matrix4f projection) {
        // the values go to the program in use
        GlProgram.useProgram(VeilShaderProgramAccess.programId(shader));
        shader.setDefaultUniforms(mode, modelView, projection, Minecraft.getInstance().getWindow());
    }

    private static String refusal(LinkedProgram program) {
        try {
            LevititeShaderConverter.convert(program);
            return "it has no ModelViewMat or ProjMat";
        } catch (IllegalArgumentException refused) {
            return refused.getMessage();
        }
    }

    /** Apart, so that Veil's classes load only once one of its programs draws. */
    private static final class Veil {
        static String name(ShaderInstance shader) {
            return String.valueOf(VeilRenderBridge.toShaderProgram(shader).getName());
        }
    }
}
