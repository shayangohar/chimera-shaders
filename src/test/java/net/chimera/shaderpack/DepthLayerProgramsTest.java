// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which water programs can draw see-through parts a depth layer at a time. */
final class DepthLayerProgramsTest {
    @Test
    void anOrdinaryOneCan(@TempDir Path root) throws IOException {
        assertTrue(PackPipelines.takesDepthLayers(water(root, 1, "", false)));
    }

    @Test
    void oneThatWritesItsDepthCannot(@TempDir Path root) throws IOException {
        assertFalse(PackPipelines.takesDepthLayers(water(root, 1, "gl_FragDepth = 0.0;", false)));
    }

    /** Conversion turns the read into the raster depth. */
    @Test
    void oneThatOnlyReadsItsDepthCan(@TempDir Path root) throws IOException {
        assertTrue(PackPipelines.takesDepthLayers(water(root, 1, "gl_FragData[0].r = gl_FragDepth;", false)));
    }

    @Test
    void aTessellatedOneCannot(@TempDir Path root) throws IOException {
        assertFalse(PackPipelines.takesDepthLayers(water(root, 1, "", true)));
    }

    /** Its varyings stay in the build for depth, as a position worked out through one rounds otherwise without it. */
    @Test
    void oneWithNoVaryingsToSpareCannot(@TempDir Path root) throws IOException {
        assertFalse(PackPipelines.takesDepthLayers(water(root, 26, "", false)));
    }

    @Test
    void aDeclarationAloneIsNoWrite() {
        assertFalse(PackPipelines.writesDepth("layout(depth_greater) out float gl_FragDepth;\nvoid main() {}"));
        assertTrue(PackPipelines.writesDepth("void main() { gl_FragDepth++; }"));
    }

    private static PackProgramPlan water(Path root, int varyings, String written, boolean tessellated)
            throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("shaders.properties"), "iris.features.optional=TESSELATION_SHADERS\n");
        StringBuilder declared = new StringBuilder();
        StringBuilder passed = new StringBuilder();
        StringBuilder sum = new StringBuilder("0.0");
        for (int i = 0; i < varyings; i++) {
            declared.append("vary vec4 v").append(i).append(";\n");
            passed.append("v").append(i).append(" = gl_Vertex * ").append(i).append(".0;\n");
            sum.append(" + v").append(i);
        }
        Files.writeString(shaders.resolve("gbuffers_water.vsh"), "#version 430 compatibility\n"
                + declared.toString().replace("vary", "out") + "void main() {\n" + passed
                + "gl_Position = ftransform();\n}\n");
        if (tessellated) {
            Files.writeString(shaders.resolve("gbuffers_water.tcs"), """
                    #version 430 compatibility
                    layout(vertices = 3) out;
                    void main() {
                        gl_out[gl_InvocationID].gl_Position = gl_in[gl_InvocationID].gl_Position;
                        gl_TessLevelOuter[0] = 1.0; gl_TessLevelOuter[1] = 1.0; gl_TessLevelOuter[2] = 1.0;
                        gl_TessLevelInner[0] = 1.0;
                    }
                    """);
            Files.writeString(shaders.resolve("gbuffers_water.tes"), """
                    #version 430 compatibility
                    layout(triangles) in;
                    out vec4 v0;
                    void main() {
                        v0 = vec4(1.0);
                        gl_Position = gl_TessCoord.x * gl_in[0].gl_Position + gl_TessCoord.y * gl_in[1].gl_Position
                                + gl_TessCoord.z * gl_in[2].gl_Position;
                    }
                    """);
        }
        Files.writeString(shaders.resolve("gbuffers_water.fsh"), "#version 430 compatibility\n"
                + declared.toString().replace("vary", "in") + "void main() {\n    gl_FragData[0] = " + sum + ";\n"
                + written + "\n}\n");
        PackProgramPlan plan = PackProbe.analyze(root).plan().program("gbuffers_water");
        assertTrue(plan.executable(), plan.deviations().toString());
        return plan;
    }
}
