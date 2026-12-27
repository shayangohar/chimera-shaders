// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the passes after the split read from before it, and what they hand back for the next frame. */
final class DlssSplitPlanTest {
    private static TargetStep step(String name, List<Integer> reads, List<Integer> writes) {
        return new TargetStep(name, reads, writes, List.of(), 1, 1, name.equals("final"), true, List.of(), List.of());
    }

    @Test
    void theTailReadsWhatTheHeadOrTheWorldWrote() {
        List<TargetStep> head = List.of(step("composite", List.of(0), List.of(3)), step("composite1", List.of(3),
                List.of(0, 6)));
        List<TargetStep> tail = List.of(step("composite2", List.of(0, 4, 5, 7), List.of(5)),
                step("composite3", List.of(5, 6), List.of(8)), step("final", List.of(8, 9), List.of()));
        assertEquals(Set.of(0, 4, 6, 7, 9), DlssSplitPlan.seeds(head, tail, Set.of(4)),
                "0 and 6 from the head, 4 from the world, 7 and 9 never written; 5 and 8 the tail's own");
    }

    @Test
    void whatTheTailWritesAndThePassesBeforeReadComesBack() {
        List<TargetStep> head = List.of(step("prepare", List.of(2), List.of(2)),
                step("composite", List.of(6), List.of(7)), step("composite1", List.of(4, 7), List.of(0)));
        List<TargetStep> tail = List.of(step("composite2", List.of(0), List.of(2, 4, 6, 7, 9)));
        assertEquals(Set.of(2, 6), DlssSplitPlan.carried(Set.of(9), target -> target != 9, head, tail, Set.of(4)),
                "2 and 6 read before written; 7 written first; 4 drawn by the world; 9 cleared each frame");
        assertEquals(Set.of(2, 6, 9), DlssSplitPlan.carried(Set.of(9), target -> true, head, tail, Set.of(4)),
                "a world read of a kept target comes back too");
    }

    /** An upscaler with no name for the target's format runs after final instead of failing; DLSS reads them all. */
    @Test
    void aColourTheUpscalerCantReadStaysAfterFinal() {
        DlssSplitPlan plan = new DlssSplitPlan("composite6", 1, List.of("final"), Set.of(1), Set.of(), Set.of(),
                null);
        assertEquals("AMD FSR can't read colortex1", plan.colourRefusal("AMD FSR", false, false, List.of(), null));
        assertNull(plan.colourRefusal("AMD FSR", true, false, List.of(), null));
        assertNull(plan.colourRefusal("NVIDIA DLSS", true, true, List.of(), null));
    }

    /** After the split passes run at window size, and the LODs' depth has the size the world is drawn at. */
    @Test
    void aTailThatReadsTheLodsDepthKeepsDlssAfterFinal(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectories(root.resolve("shaders"));
        Files.writeString(shaders.resolve("composite.fsh"), """
                #version 330 compatibility
                uniform sampler2D colortex0;
                /* RENDERTARGETS: 0 */
                layout(location = 0) out vec4 color;
                vec3 TAA(inout vec3 Color) { return Color; }
                void main() { vec3 c = texelFetch(colortex0, ivec2(0.5 * gl_FragCoord.xy), 0).rgb; color.rgb = TAA(c); }
                """);
        Files.writeString(shaders.resolve("final.fsh"), """
                #version 330 compatibility
                uniform sampler2D colortex0;
                uniform sampler2D dhDepthTex0;
                in vec2 at;
                void main() { gl_FragColor = texture(colortex0, at) * texture(dhDepthTex0, at).r; }
                """);
        assertNull(split(root).refusal(), "without Distant Horizons");
        PackEngineDefines.setDistantHorizons(true);
        try {
            assertEquals("final reads the LODs' depth", split(root).refusal());
        } finally {
            PackEngineDefines.setDistantHorizons(false);
        }
    }

    private static DlssSplitPlan split(Path root) {
        PackProbe.Analysis analysis = PackProbe.analyze(root);
        PackPlan plan = analysis.plan();
        return DlssSplitPlan.of("Mellow", plan.activePrograms(), PackTargetGraphPlan.build(plan.activePrograms(),
                analysis.config(), plan.resources(), 1280, 720, 8, 16384), plan.resources(), Set.of());
    }

    /** FSR upscales no alpha, so it stays after final where a pass picks the colour's. */
    @Test
    void aReadOfTheAlphaAloneIsFound() {
        assertTrue(DlssSplitPlan.picksAlpha("float coc = texture(colortex0, uv + vec2(max(x, 0.0), 0.0)).a;",
                "colortex0"));
        assertTrue(DlssSplitPlan.picksAlpha("x = texelFetch( colortex0 , ivec2(p), 0 ) .ga;", "colortex0"));
        assertTrue(DlssSplitPlan.picksAlpha("vec4 c = texture(colortex0, uv); float coc = c.w;", "colortex0"));
        assertTrue(DlssSplitPlan.picksAlpha("float coc = bicubic(colortex0, uv).a;", "colortex0"));
        assertFalse(DlssSplitPlan.picksAlpha("vec3 c = texture(colortex0, uv).rgb;", "colortex0"));
        assertFalse(DlssSplitPlan.picksAlpha("vec4 c = texture(colortex0, uv); o = c.rgb; vec4 cc; x = cc.a;",
                "colortex0"), "another variable's");
        assertFalse(DlssSplitPlan.picksAlpha("vec4 s = f(); x = s.w; vec3 s = texture(colortex0, uv).rgb;",
                "colortex0"), "a name used again for a read without alpha");
        assertFalse(DlssSplitPlan.picksAlpha("vec4 c = texture(colortex0, uv); d = texture(colortex0, uv).rgba;",
                "colortex0"), "all four may only pass through");
        assertFalse(DlssSplitPlan.picksAlpha("float a = texture(colortex01, uv).a;", "colortex0"), "another sampler");
    }
}
