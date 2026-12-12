// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.chimera.render.shader.GlslCompiler;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;

/** Chimera's one uniform block holds Flywheel's uniforms where the values are written. */
final class FlwUniformTest {
    private static final Pattern MEMBER = Pattern.compile("^\\s+(?:layout\\(offset = \\d+\\) )?"
            + "((?:mat|vec|ivec)[234]|float|u?int) (\\w+);", Pattern.MULTILINE);

    /** The block states each member's offset, which the compiler refuses unless std140 allows it there. */
    @Test
    void theCompilerAcceptsEveryOffset() {
        String shader = "#version 460\n" + FlwUniform.glsl(0)
                + "void main() { gl_Position = flw_viewProjection * vec4(flw_renderOrigin, flw_dimension); }\n";
        MemoryUtil.memFree(GlslCompiler.compile("uniforms.vert", shader, Shaderc.shaderc_glsl_vertex_shader,
                options -> {}));
        FlwUniform last = FlwUniform.values()[FlwUniform.values().length - 1];
        assertEquals(0, FlwUniform.BYTES % 16);
        assertTrue(FlwUniform.BYTES >= last.offset() + 4 && FlwUniform.BYTES < last.offset() + 4 + 16);
    }

    private static List<String> members(String glsl) {
        List<String> members = new ArrayList<>();
        Matcher member = MEMBER.matcher(glsl);
        while (member.find()) members.add(member.group(1) + " " + member.group(2));
        return members;
    }

    /** Run with {@code -Pchimera.create.jar=<Create's jar>}, which bundles Flywheel. */
    @Test
    void theBlockHoldsWhatFlywheelsBlocksDo() throws IOException {
        String create = System.getProperty("chimera.create.jar", "");
        assumeTrue(!create.isBlank(), "needs -Pchimera.create.jar");
        ModShaders files = new ModShaders();
        try (InputStream jar = Files.newInputStream(Path.of(create))) {
            files.add(jar);
        }
        List<String> flywheels = new ArrayList<>();
        for (String block : List.of("frame", "fog", "options", "player", "level")) {
            String glsl = files.read(ResourceLocation.parse("flywheel:internal/uniforms/" + block + ".glsl"));
            flywheels.addAll(members(glsl.substring(glsl.indexOf("uniform _Flw"))));
        }
        // the debug mode is a define here, and order-independent transparency is not built
        assertTrue(flywheels.remove("uint _flw_debugMode") && flywheels.remove("float _flw_oitNoise"));
        List<String> ours = members(FlwUniform.glsl(0));
        ours.removeIf(member -> member.contains(" _chimera_"));
        assertEquals(flywheels, ours);
        assertEquals(FlwUniform.CLOCK_BYTES, FlwUniform.CAMERA_IN_FLUID.offset() - FlwUniform.TICKS.offset());
    }
}
