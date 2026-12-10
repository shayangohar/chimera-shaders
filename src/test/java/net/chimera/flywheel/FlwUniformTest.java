// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import net.chimera.render.shader.GlslCompiler;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;

/** The offsets Chimera writes the uniforms at are the ones the compiled block reads them from. */
final class FlwUniformTest {
    private static final int OP_NAME = 5;
    private static final int OP_MEMBER_NAME = 6;
    private static final int OP_MEMBER_DECORATE = 72;
    private static final int DECORATION_OFFSET = 35;

    @Test
    void everyUniformSitsWhereTheCompilerPutsIt() {
        String shader = "#version 460\n" + FlwUniform.glsl(0)
                + "void main() { gl_Position = flw_viewProjection * vec4(flw_renderOrigin, flw_dimension); }\n";
        ByteBuffer spirv = GlslCompiler.compile("uniforms.vert", shader, Shaderc.shaderc_glsl_vertex_shader,
                options -> {});
        Map<String, Integer> compiled;
        try {
            compiled = memberOffsets(spirv, "_ChimeraFlywheelUniforms");
        } finally {
            MemoryUtil.memFree(spirv);
        }
        assertEquals(FlwUniform.values().length, compiled.size());
        int end = 0;
        for (FlwUniform uniform : FlwUniform.values()) {
            assertEquals(compiled.get(uniform.glslName()), uniform.offset(), uniform.glslName());
            end = Math.max(end, uniform.offset());
        }
        assertEquals(0, FlwUniform.BYTES % 16);
        assertTrue(FlwUniform.BYTES > end && FlwUniform.BYTES <= end + 16 + 4, "the block ends after its last value");
    }

    /** The byte offset of each member of the struct called {@code block}, by member name. */
    private static Map<String, Integer> memberOffsets(ByteBuffer spirv, String block) {
        IntBuffer words = spirv.duplicate().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
        int struct = -1;
        Map<Long, String> names = new HashMap<>();
        Map<Long, Integer> offsets = new HashMap<>();
        for (int at = 5; at < words.limit(); at += words.get(at) >>> 16) {
            int length = words.get(at) >>> 16;
            int opcode = words.get(at) & 0xFFFF;
            if (opcode == OP_NAME && block.equals(string(words, at + 2, at + length))) struct = words.get(at + 1);
            if (opcode != OP_MEMBER_NAME && opcode != OP_MEMBER_DECORATE) continue;
            // the struct's id and the member's index
            long member = (long) words.get(at + 1) << 32 | words.get(at + 2);
            if (opcode == OP_MEMBER_NAME) names.put(member, string(words, at + 3, at + length));
            else if (words.get(at + 3) == DECORATION_OFFSET) offsets.put(member, words.get(at + 4));
        }
        Map<String, Integer> byName = new HashMap<>();
        for (Map.Entry<Long, String> name : names.entrySet()) {
            if ((int) (name.getKey() >>> 32) == struct) byName.put(name.getValue(), offsets.get(name.getKey()));
        }
        return byName;
    }

    private static String string(IntBuffer words, int from, int to) {
        ByteBuffer bytes = ByteBuffer.allocate((to - from) * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int at = from; at < to; at++) bytes.putInt(words.get(at));
        String text = new String(bytes.array(), StandardCharsets.UTF_8);
        return text.substring(0, text.indexOf('\0'));
    }
}
