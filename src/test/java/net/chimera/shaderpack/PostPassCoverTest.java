// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PostPassCoverTest {
    private static final String WRITES_TWO = "uniform sampler2D colortex7;\nvarying vec2 texcoord;\n"
            + "/* RENDERTARGETS: 7,2 */\nvoid main() {\n    gl_FragData[0] = texture2D(colortex7, texcoord);\n"
            + "    gl_FragData[1] = vec4(1.0);\n}\n";
    private static final String QUAD = "varying vec2 texcoord;\nvoid main() {\n    gl_Position = ftransform();\n"
            + "    texcoord = gl_MultiTexCoord0.xy;\n}\n";

    @Test
    void aPlainPassCoversWhatItWrites(@TempDir Path root) throws Exception {
        assertEquals(bits(7, 2), covers(root, WRITES_TWO, null, ""));
        assertEquals(bits(7, 2), covers(root.resolve("quad"), WRITES_TWO, QUAD, ""));
    }

    /** As in Iris, a composite pass takes only blend.<program>; a per-buffer entry is ignored. */
    @Test
    void aBlendedPassCoversNothing(@TempDir Path root) throws Exception {
        assertEquals(0, covers(root, WRITES_TWO, null, "blend.composite=ONE ONE ONE ONE\n"));
        assertEquals(bits(7, 2), covers(root.resolve("buffer"), WRITES_TWO, null,
                "blend.composite.colortex2=ONE ONE ONE ONE\n"));
        assertEquals(bits(7, 2), covers(root.resolve("off"), WRITES_TWO, null, "blend.composite=off\n"));
    }

    @Test
    void aDirectiveTargetTheShaderNeverWritesIsNotCovered(@TempDir Path root) throws Exception {
        String one = "varying vec2 texcoord;\n/* RENDERTARGETS: 7,2 */\nvoid main() {\n"
                + "    gl_FragData[0] = vec4(texcoord, 0.0, 1.0);\n}\n";
        assertEquals(bits(7), covers(root, one, null, ""));
    }

    /** A driver may store only the channels written, so .rgb alone leaves alpha as the attachment held it. */
    @Test
    void anOutputWrittenByChannelIsNotCovered(@TempDir Path root) throws Exception {
        String rgb = WRITES_TWO.replace("gl_FragData[0] = texture2D(colortex7, texcoord);",
                "gl_FragData[0].rgb = texture2D(colortex7, texcoord).rgb;");
        assertEquals(bits(2), covers(root, rgb, null, ""));
    }

    @Test
    void aFragmentThatCanDropItselfCoversNothing() {
        for (String drop : List.of("discard;", "demote;", "terminateInvocation;", "gl_SampleMask[0] = 1;")) {
            assertFalse(PostPassCover.wholeFragments("void main() { " + drop + " }"), drop);
        }
        assertTrue(PostPassCover.wholeFragments("void main() { /* discard */ }"));
    }

    @Test
    void aDiscardCoversNothing(@TempDir Path root) throws Exception {
        String discards = WRITES_TWO.replace("void main() {\n", "void main() {\n    if (texcoord.x > 0.5) discard;\n");
        assertEquals(0, covers(root, discards, null, ""));
        String commented = WRITES_TWO.replace("void main() {\n", "void main() {\n    // no discard here\n");
        assertEquals(bits(7, 2), covers(root.resolve("comment"), commented, null, ""));
    }

    @Test
    void aMovedOrPartialQuadCoversNothing(@TempDir Path root) throws Exception {
        String scaled = QUAD.replace("ftransform();\n", "ftransform();\n    gl_Position.xy *= 0.5;\n");
        String conditional = QUAD.replace("    gl_Position = ftransform();\n",
                "    if (gl_MultiTexCoord0.x > 2.0) gl_Position = ftransform();\n");
        String leaves = QUAD.replace("    gl_Position = ftransform();\n",
                "    if (gl_MultiTexCoord0.x > 2.0) return;\n    gl_Position = ftransform();\n");
        String after = QUAD.replace("    texcoord = gl_MultiTexCoord0.xy;\n",
                "    texcoord = gl_MultiTexCoord0.xy;\n    if (texcoord.x > 2.0) return;\n");
        assertEquals(0, covers(root.resolve("scaled"), WRITES_TWO, scaled, ""));
        assertEquals(0, covers(root.resolve("conditional"), WRITES_TWO, conditional, ""));
        assertEquals(0, covers(root.resolve("leaves"), WRITES_TWO, leaves, ""));
        assertEquals(bits(7, 2), covers(root.resolve("after"), WRITES_TWO, after, ""),
                "a return once the position is set draws the whole quad");
    }

    @Test
    void aStageWithoutChimerasMainIsNotFullscreen() {
        assertEquals(true, PostPassCover.fullscreen(null));
        String clipped = "void chimeraPostMain() { gl_Position = chimeraFullscreenPosition(); "
                + "gl_ClipDistance[0] = 1.0; }" + PostVertexBridge.MAIN_SUFFIX;
        assertEquals(false, PostPassCover.fullscreen(clipped));
        assertEquals(false, PostPassCover.fullscreen("void main() { gl_Position = vec4(0.0); }\n"));
        String nested = "void place() { gl_Position = chimeraFullscreenPosition(); }\n"
                + "void chimeraPostMain() { place(); }" + PostVertexBridge.MAIN_SUFFIX;
        assertEquals(false, PostPassCover.fullscreen(nested));
        String unset = "void chimeraPostMain() { }" + PostVertexBridge.MAIN_SUFFIX;
        assertEquals(false, PostPassCover.fullscreen(unset));
        String top = "void chimeraPostMain() { gl_Position = chimeraFullscreenPosition(); }"
                + PostVertexBridge.MAIN_SUFFIX;
        assertEquals(true, PostPassCover.fullscreen(top));
    }

    private static int covers(Path root, String fragment, String vertex, String properties) throws Exception {
        Path shaders = Files.createDirectories(root.resolve("shaders"));
        Files.writeString(shaders.resolve("composite.fsh"), "#version 120\n" + fragment);
        if (vertex != null) Files.writeString(shaders.resolve("composite.vsh"), "#version 120\n" + vertex);
        Files.writeString(shaders.resolve("final.fsh"), "#version 120\nuniform sampler2D colortex0;\n"
                + "varying vec2 texcoord;\nvoid main() {\n    gl_FragColor = texture2D(colortex0, texcoord);\n}\n");
        Files.writeString(shaders.resolve("shaders.properties"), properties);
        PackProgramPlan composite = PackProbe.analyze(root).plan().program("composite");
        assertEquals(true, composite.executable(), "the fixture must plan: " + composite.deviations());
        return PostPassCover.targets(composite);
    }

    private static int bits(int... targets) {
        int mask = 0;
        for (int target : targets) mask |= 1 << target;
        return mask;
    }
}
