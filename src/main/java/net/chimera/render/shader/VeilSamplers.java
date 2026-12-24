// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.vulkanmod.gl.GlProgram;
import net.vulkanmod.gl.GlProgram.LinkedProgram;
import net.vulkanmod.vulkan.shader.parser.LevititeShaderConverter.Result;
import net.vulkanmod.vulkan.shader.parser.LevititeShaderConverter.UniformField;
import net.vulkanmod.vulkan.texture.VTextureSelector;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.lwjgl.opengl.GL20;

/**
 * The textures of the programs mods bring through Veil. VulkanMod keeps the screen's picture top row first, where
 * OpenGL has the bottom row first, and allows for that in Minecraft's own shaders only. A read at gl_FragCoord would
 * come out upside down, as Vulkan counts that from the top as well.
 */
public final class VeilSamplers {
    private static final String TOP_FIRST = "ChimeraTopFirst_";
    private static final Pattern DECLARED = Pattern.compile("\\buniform\\s+sampler2D\\s+(\\w+)\\s*;");

    private VeilSamplers() {}

    /** {@code program} without the textures it never reads, and reading the others the right way up. */
    static LinkedProgram prepared(LinkedProgram program) {
        return VeilPrograms.edited(VeilPrograms.edited(program, stage -> stage != GL20.GL_FRAGMENT_SHADER,
                source -> prepared(source, false)), stage -> stage == GL20.GL_FRAGMENT_SHADER,
                source -> prepared(source, true));
    }

    static String prepared(String source, boolean fragment) {
        String code = source;
        Matcher declared = DECLARED.matcher(source);
        while (declared.find()) {
            String name = declared.group(1);
            // OpenGL leaves such a one out. Told of it, Veil gives the textures around it the wrong units
            boolean read = Pattern.compile("\\b" + name + "\\b").matcher(source).find(declared.end());
            code = read ? upright(code, declared.group(), name, fragment) : code.replace(declared.group(), "");
        }
        return code;
    }

    /** {@code code} with the reads of {@code texture} going through functions that turn a top-first one round. */
    private static String upright(String code, String declaration, String texture, boolean fragment) {
        String flag = TOP_FIRST + texture;
        String at = "vec2(at.x, " + flag + " != 0 ? 1.0 - at.y : at.y)";
        String texel = "ivec2(at.x, " + flag + " != 0 ? textureSize(" + texture + ", level).y - 1 - at.y : at.y)";
        String[][] reads = {
                {"texture", "vec2 at", at},
                // a bias is for fragments only
                {fragment ? "texture" : "", "vec2 at, float bias", at + ", bias"},
                {"textureLod", "vec2 at, float level", at + ", level"},
                {"texelFetch", "ivec2 at, int level", texel + ", level"}};
        StringBuilder functions = new StringBuilder();
        String turned = code;
        for (String[] read : reads) {
            String function = "Chimera_" + read[0] + "_" + texture;
            Pattern call = Pattern.compile("\\b" + read[0] + "\\s*\\(\\s*" + texture + "\\s*,");
            if (read[0].isEmpty() || !call.matcher(code).find()) continue;
            turned = call.matcher(turned).replaceAll(function + "(");
            functions.append("vec4 ").append(function).append('(').append(read[1]).append(") { return ")
                    .append(read[0]).append('(').append(texture).append(", ").append(read[2]).append("); }\n");
        }
        return functions.isEmpty() ? code : turned.replace(declaration,
                declaration + "\nuniform int " + flag + ";\n" + functions);
    }

    /** Tells {@code program} which of its textures are top row first now. */
    public static void fill(int program) {
        Result converted = GlProgram.convertedProgram(program);
        if (converted == null) return;
        for (UniformField uniform : converted.uniforms()) {
            if (!uniform.name().startsWith(TOP_FIRST)) continue;
            VulkanImage image = image(program, uniform.name().substring(TOP_FIRST.length()));
            GlProgram.uniformBuffer(program, uniform.name())
                    .putInt(0, image != null && image.requiresGlDownloadFlip(0) ? 1 : 0);
        }
    }

    /** What {@code program} reads as {@code texture}, null for nothing. */
    static VulkanImage image(int program, String texture) {
        return VTextureSelector.getImage(GlProgram.uniformBuffer(program, texture).getInt(0));
    }
}
