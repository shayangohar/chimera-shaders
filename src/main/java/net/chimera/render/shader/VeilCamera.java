// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import foundry.veil.api.client.registry.VeilShaderBufferRegistry;
import foundry.veil.api.client.render.VeilRenderSystem;
import foundry.veil.api.client.render.shader.block.ShaderBlock;
import java.nio.ByteBuffer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.vulkanmod.gl.GlProgram;
import net.vulkanmod.gl.GlProgram.LinkedProgram;
import net.vulkanmod.vulkan.shader.parser.LevititeShaderConverter.Result;
import net.vulkanmod.vulkan.shader.parser.LevititeShaderConverter.UniformField;

/**
 * Veil's camera, which its programs read from a uniform block. VulkanMod converts no program with a block, so what one
 * reads of the camera becomes plain uniforms, set before each draw.
 */
public final class VeilCamera {
    private static final String PREFIX = "ChimeraCamera_";
    /** How Veil names the blocks it writes itself. */
    private static final Pattern VEIL_BLOCK = Pattern.compile("\\buniform\\s+VeilBuffer\\d+\\s*\\{");

    private VeilCamera() {}

    /** {@code program} without the camera's block; the same one when it has none. */
    static LinkedProgram withoutBlock(LinkedProgram program) {
        return VeilPrograms.edited(program, stage -> true,
                source -> VEIL_BLOCK.matcher(source).find() ? withoutBlock(source, Veil.block()) : source);
    }

    /** {@code source} with the members it reads of {@code block} as plain uniforms. */
    static String withoutBlock(String source, String block) {
        Matcher found = Pattern.compile("(?:\\blayout\\s*\\([^)]*\\)\\s*)?\\buniform\\s+" + block
                + "\\s*\\{([^}]*)}\\s*(\\w*)\\s*;").matcher(source);
        if (!found.find()) return source;
        String instance = found.group(2).isEmpty() ? "\\b" : "\\b" + found.group(2) + "\\s*\\.\\s*";
        String code = source.substring(found.end());
        StringBuilder uniforms = new StringBuilder();
        for (String member : found.group(1).strip().split("\\s*;\\s*")) {
            String[] declared = member.split("\\s+");
            String name = declared[declared.length - 1];
            String read = code.replaceAll(instance + name + "\\b", PREFIX + name);
            if (read.equals(code)) continue;
            code = read;
            uniforms.append("uniform ").append(declared[declared.length - 2]).append(' ').append(PREFIX).append(name)
                    .append(";\n");
        }
        return source.substring(0, found.start()) + uniforms + code;
    }

    /** Sets what {@code program} reads of the camera to what Veil has now. */
    public static void fill(int program) {
        Result converted = GlProgram.convertedProgram(program);
        if (converted == null) return;
        for (UniformField uniform : converted.uniforms()) {
            if (!uniform.name().startsWith(PREFIX)) continue;
            Veil.write(uniform.name().substring(PREFIX.length()),
                    GlProgram.uniformBuffer(program, uniform.name()).buffer);
        }
    }

    /** Stands in for the camera's block, which Veil makes, and keeps its camera for, only where a program has it. */
    public static final class NoBlock implements ShaderBlock<Object> {
        private static final NoBlock INSTANCE = new NoBlock();

        private NoBlock() {}

        /** {@code block}, or a stand-in when there is none. */
        public static ShaderBlock<?> instead(ShaderBlock<?> block) {
            return block == null ? INSTANCE : block;
        }

        @Override
        public void set(Object value) {}

        @Override
        public Object getValue() {
            return null;
        }

        @Override
        public void free() {}
    }

    /** Apart, so that Veil's classes load only once one of its programs reads the camera. */
    private static final class Veil {
        static String block() {
            return VeilShaderBufferRegistry.CAMERA.get().name();
        }

        static void write(String member, ByteBuffer value) {
            VeilShaderBufferRegistry.CAMERA.get().fields().get(member)
                    .write(VeilRenderSystem.renderer().getCameraMatrices(), 0, value);
        }
    }
}
