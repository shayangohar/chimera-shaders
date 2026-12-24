// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.chimera.render.shader.ChimeraShaderLoader;
import net.chimera.render.shader.ChimeraTerrainPipelines;
import net.chimera.render.shader.GlslCompiler;
import net.chimera.shaderpack.PackDescriptorLayout;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;

/** The shader for ships outside the level. */
final class PlainShipsTest {
    private static final String VERTEX = ChimeraShaderLoader.loadSource("chimera_ship/chimera_ship.vsh");
    private static final String FRAGMENT = ChimeraShaderLoader.loadSource("chimera_ship/chimera_ship.fsh");

    @Test
    void itsBlocksAreWhatItsConfigLaysOut() {
        var layout = PackDescriptorLayout.fromJson(ChimeraShaderLoader.loadJson("chimera_ship.json"));
        assertEquals(members(VERTEX, "ViewUBO"), names(layout.uniformBlocks().get(0)));
        assertEquals(members(FRAGMENT, "FragmentUBO"), names(layout.uniformBlocks().get(1)));
        assertEquals(members(VERTEX, "Push"), names(layout.pushConstants()));
        assertEquals(List.of(new PackDescriptorLayout.ImageSlot(2, "sampler2D", "Sampler0", 0),
                new PackDescriptorLayout.ImageSlot(3, "sampler2D", "Sampler2", 2)), layout.images());
    }

    @Test
    void compiles() {
        compile(VERTEX, Shaderc.shaderc_glsl_vertex_shader);
        compile(ChimeraTerrainPipelines.withSeparateAo(VERTEX), Shaderc.shaderc_glsl_vertex_shader);
        compile(FRAGMENT, Shaderc.shaderc_glsl_fragment_shader);
    }

    private static void compile(String source, int kind) {
        var module = GlslCompiler.compile("chimera_ship", source, kind, GlslCompiler.Settings.OPTIMIZED);
        assertTrue(module.remaining() > 0);
        MemoryUtil.memFree(module);
    }

    private static List<String> names(PackDescriptorLayout.UniformBlock block) {
        return block.fields().stream().map(field -> field.type() + " " + field.name()).toList();
    }

    private static List<String> members(String source, String block) {
        String open = "uniform " + block + " {";
        int start = source.indexOf(open) + open.length();
        return source.substring(start, source.indexOf("};", start)).lines().map(String::trim)
                .filter(line -> !line.isEmpty()).map(line -> line.substring(0, line.indexOf(';'))).toList();
    }
}
