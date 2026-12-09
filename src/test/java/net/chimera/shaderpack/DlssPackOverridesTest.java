// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import net.chimera.shaderpack.options.OptionFile;
import net.chimera.shaderpack.options.ShaderPackOptions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** While DLSS is on, a pack's own TAA, jitter and render scale are set off by family, for the load alone. */
final class DlssPackOverridesTest {
    @AfterEach
    void off() {
        DlssPackOverrides.setEnabled(false);
    }

    private static Path pack(Path dir, String settings, String properties) throws IOException {
        Path shaders = Files.createDirectories(dir.resolve("Pack/shaders"));
        // a define is a toggle only where the sources test it
        StringBuilder tested = new StringBuilder(settings);
        for (String line : settings.split("\n")) {
            String[] words = line.replace("//", "").trim().split("\\s+");
            if (words.length == 2 && words[0].equals("#define")) {
                tested.append("#ifdef ").append(words[1]).append("\n#endif\n");
            }
        }
        Files.writeString(shaders.resolve("settings.glsl"), tested.toString());
        Files.writeString(shaders.resolve("composite.fsh"), """
                #version 120
                #include "/settings.glsl"
                void main() { gl_FragColor = vec4(1.0); }
                """);
        Files.writeString(shaders.resolve("composite.vsh"), "#version 120\nvoid main() { gl_Position = vec4(0.0); }\n");
        Files.writeString(shaders.resolve("shaders.properties"), properties);
        return shaders.getParent();
    }

    private static ShaderPackOptions options(Path dir, String settings) throws IOException {
        return ShaderPackOptions.load(pack(dir, settings, "").resolve("shaders"), Map.of());
    }

    @Test
    void familiesAreToldApartByWhatTheyDeclare(@TempDir Path dir) throws IOException {
        assertEquals(Map.of("TAA_DEFINE", "0"), DlssPackOverrides.forPack(options(dir.resolve("a"),
                "#define TAA_DEFINE -1 //[-1 0 1]\n")).options());
        // BSL's TAA_MODE picks a mode; Rethinking Voxels' 0 turns TAA off
        DlssPackOverrides.Overrides bsl = DlssPackOverrides.forPack(options(dir.resolve("b"),
                "#define TAA\n#define TAA_MODE 0 //[0 1]\n//#define TAA_SELECTIVE\n"));
        assertEquals("BSL", bsl.family());
        assertEquals(Map.of("TAA", "false"), bsl.options());
        assertEquals(Map.of("TAA_MODE", "0"), DlssPackOverrides.forPack(options(dir.resolve("c"),
                "#define TAA\n#define TAA_MODE 1 //[1 2 0]\n#define TAA_MOVEMENT_IMPROVEMENT_FILTER\n")).options());
        assertEquals(Map.of("TAA", "0", "RENDER_SCALE_OPTION", "100"), DlssPackOverrides.forPack(options(
                dir.resolve("d"), "#define TAA 1 //[0 1]\n#define RENDER_SCALE_OPTION 75 //[25 50 75 100]\n"))
                .options());
        DlssPackOverrides.Overrides kappa = DlssPackOverrides.forPack(options(dir.resolve("e"),
                "#define taaEnabled\n#define TAAU_FXAA_PostPass\n#define ResolutionScale 0.75 //[0.5 0.75 1.0]\n"));
        assertEquals(Map.of("ResolutionScale", "1.0", "TAAU_FXAA_PostPass", "false"), kappa.options(),
                "only the names the pack declares");
        assertEquals(Set.of("taaOffset"), kappa.zeroedUniforms());
        assertEquals(DlssPackOverrides.TaaState.PARTIAL, kappa.state(), "Kappa's TAAU always runs");
        DlssPackOverrides.Overrides lone = DlssPackOverrides.forPack(options(dir.resolve("f"),
                "#define TAA_MODE 0 //[0 1]\n"));
        assertEquals(DlssPackOverrides.TaaState.UNKNOWN, lone.state(), "a lone TAA_MODE names no family");
        assertTrue(lone.isEmpty());
        // AstraLex's AA runs to 5 and Lux's to 2; both take 0
        assertEquals("AstraLex", DlssPackOverrides.forPack(options(dir.resolve("g"),
                "#define AA 3 //[0 1 2 3 4 5]\n#define TAA_VERSION_1\n")).family());
        assertEquals("Lux", DlssPackOverrides.forPack(options(dir.resolve("h"), "#define AA 2 //[0 1 2]\n")).family());
        assertEquals(Map.of("TAA", "false"), DlssPackOverrides.forPack(options(dir.resolve("i"), "#define TAA\n"))
                .options(), "a plain TAA switch is off");
    }

    @Test
    void aFamilySkipsAProgramNoOptionTurnsOff(@TempDir Path dir) throws IOException {
        Path pack = pack(dir, "#define TEMPORAL_FILTER\n#define TAA_GLSL\n", "");
        Path shaders = pack.resolve("shaders");
        Files.writeString(shaders.resolve("composite79.fsh"), Files.readString(shaders.resolve("composite.fsh")));
        Files.writeString(shaders.resolve("composite79.vsh"), Files.readString(shaders.resolve("composite.vsh")));
        assertTrue(runs(pack, "composite79"));
        DlssPackOverrides.setEnabled(true);
        assertFalse(runs(pack, "composite79"));
        assertTrue(runs(pack, "composite"));
    }

    private static boolean runs(Path pack, String program) {
        try (PackSource.LoadResult loaded = PackSource.loadResult(pack)) {
            return PackProbe.analyze(pack, loaded).plan().programs().stream()
                    .anyMatch(plan -> plan.name().equals(program) && plan.executable());
        }
    }

    @Test
    void theLoadTakesTheOverridesAndThePlayerKeepsTheirValues(@TempDir Path dir) throws IOException {
        Path pack = pack(dir, "#define TAA_DEFINE -1 //[-1 0 1]\n#define RP_MODE 1 //[0 1]\n",
                "profile.HIGH=TAA_DEFINE=1\n");
        Files.writeString(dir.resolve("Pack.txt"), "TAA_DEFINE=1\n");
        DlssPackOverrides.setEnabled(true);
        try (PackSource.LoadResult loaded = PackSource.loadResult(pack)) {
            StagedOptions options = loaded.options();
            assertEquals("0", options.applied().choiceOrDefault("TAA_DEFINE"));
            assertEquals("1", options.chosen().choiceOrDefault("TAA_DEFINE"), "the screen shows the player's value");
            assertEquals("HIGH", options.profileName(), "the profile follows the player's values");
            assertEquals("Profile: HIGH (+0 options changed by user)", options.profileInfo());
            assertTrue(Files.readString(loaded.shadersDir().resolve("settings.glsl"))
                    .contains("#define TAA_DEFINE 0 //"), "the sources take DLSS's value");
            assertTrue(loaded.deviations().contains("DLSS_OPTION_OVERRIDE:TAA_DEFINE"));
            options.saveOptionFile(pack);
        }
        assertEquals(Map.of("TAA_DEFINE", "1"), OptionFile.read(dir.resolve("Pack.txt")), "never written");

        DlssPackOverrides.setEnabled(false);
        try (PackSource.LoadResult loaded = PackSource.loadResult(pack)) {
            assertEquals("1", loaded.options().applied().choiceOrDefault("TAA_DEFINE"), "only while DLSS is on");
            assertFalse(loaded.deviations().stream().anyMatch(value -> value.startsWith("DLSS_")));
        }
    }

    @Test
    void aJvmOverrideWinsOverDlss(@TempDir Path dir) throws IOException {
        Path pack = pack(dir, "#define TAA_DEFINE -1 //[-1 0 1]\n", "");
        DlssPackOverrides.setEnabled(true);
        String previous = System.setProperty("chimera.option.TAA_DEFINE", "1");
        try (PackSource.LoadResult loaded = PackSource.loadResult(pack)) {
            assertEquals("1", loaded.options().applied().choiceOrDefault("TAA_DEFINE"));
            DlssPackOverrides.Overrides dlss = loaded.options().dlss();
            assertTrue(dlss.options().isEmpty());
            assertEquals("pack TAA partial (Complementary)", dlss.status(), "the override keeps it on");
            assertEquals("-Dchimera.option keeps TAA_DEFINE", dlss.remains());
            System.setProperty("chimera.option.TAA_DEFINE", "0");
            assertEquals("pack TAA off (Complementary)", dlss(pack).status(), "the override turns it off itself");
        } finally {
            if (previous == null) System.clearProperty("chimera.option.TAA_DEFINE");
            else System.setProperty("chimera.option.TAA_DEFINE", previous);
        }
    }

    @Test
    void theProfileThePlayerChoseKeepsItsProgramsOff(@TempDir Path dir) throws IOException {
        Path pack = pack(dir, "#define TAA_DEFINE -1 //[-1 0 1]\n", "profile.HIGH=TAA_DEFINE=1 !program.composite1\n");
        Files.writeString(dir.resolve("Pack.txt"), "TAA_DEFINE=1\n");
        DlssPackOverrides.setEnabled(true);
        try (PackSource.LoadResult loaded = PackSource.loadResult(pack)) {
            assertEquals("0", loaded.options().applied().choiceOrDefault("TAA_DEFINE"));
            assertEquals(Set.of("composite1"), loaded.options().disabledPrograms(), "though DLSS's values match none");
        }
    }

    @Test
    void aToggleDlssTurnsOffStaysThePlayers(@TempDir Path dir) throws IOException {
        Path pack = pack(dir, "#define TAA\n#define TAA_MODE 0 //[0 1]\n#define TAA_SELECTIVE\n", "");
        DlssPackOverrides.setEnabled(true);
        try (PackSource.LoadResult loaded = PackSource.loadResult(pack)) {
            assertFalse(loaded.options().applied().toggleOrDefault("TAA"));
            assertTrue(loaded.options().chosen().toggleOrDefault("TAA"));
        }
    }

    @Test
    void theLoadSaysWhatBecameOfThePacksTaa(@TempDir Path dir) throws IOException {
        DlssPackOverrides.setEnabled(true);
        assertEquals("pack TAA off (BSL)", dlss(pack(dir.resolve("a"),
                "#define TAA\n#define TAA_MODE 0 //[0 1]\n#define TAA_SELECTIVE\n", "")).status());
        Path already = pack(dir.resolve("b"), "#define TAA_DEFINE -1 //[-1 0 1]\n", "");
        Files.writeString(dir.resolve("b/Pack.txt"), "TAA_DEFINE=0\n");
        try (PackSource.LoadResult loaded = PackSource.loadResult(already)) {
            DlssPackOverrides.Overrides dlss = loaded.options().dlss();
            assertEquals("pack TAA off (Complementary)", dlss.status());
            assertEquals(Map.of("TAA_DEFINE", "0"), dlss.options(), "held, so the settings screen shows it set");
            assertEquals(Map.of(), dlss.previous());
            assertFalse(loaded.deviations().contains("DLSS_OPTION_OVERRIDE:TAA_DEFINE"), "nothing to override");
        }
        assertEquals("pack TAA partial (Kappa)", dlss(pack(dir.resolve("c"), "#define taaEnabled\n"
                + "#define TAAU_FXAA_PostPass\n#define ResolutionScale 0.75 //[0.5 0.75 1.0]\n", "")).status());
        assertEquals("no pack TAA", dlss(pack(dir.resolve("d"), "#define FXAA\n", "")).status());
    }

    @Test
    void anUnknownPacksTaaSettingsAreNamedForThePlayer(@TempDir Path dir) throws IOException {
        Path pack = pack(dir, "#define AA_METHOD 2 //[0 1 2]\n#define TEMPORAL_DENOISE\n#define TAA_ON 1 //[0 1]\n",
                "screen=AA_METHOD TEMPORAL_DENOISE\n");
        Files.createDirectories(pack.resolve("shaders/lang"));
        Files.writeString(pack.resolve("shaders/lang/en_us.lang"), "value.AA_METHOD.2=§aTAA\n");
        Files.writeString(dir.resolve("Pack.txt"), "AA_METHOD=1\n");
        DlssPackOverrides.setEnabled(true);
        try (PackSource.LoadResult loaded = PackSource.loadResult(pack)) {
            DlssPackOverrides.Overrides dlss = loaded.options().dlss();
            assertEquals(DlssPackOverrides.TaaState.UNKNOWN, dlss.state());
            // a denoiser's TEMPORAL isn't TAA, and a setting no screen shows keeps its default
            assertEquals(Map.of("AA_METHOD", "1"), dlss.unknown(), "named by a value's label, at the player's value");
            assertEquals("pack TAA unknown (AA_METHOD)", dlss.status());
            assertEquals("AA_METHOD=1", dlss.describe());
            assertEquals("1", loaded.options().applied().choiceOrDefault("AA_METHOD"), "left to the player");
        }
    }

    /** An unknown pack's TAA switch the player turned off is off; a choice, or a NO_ switch, can't be read so. */
    @Test
    void anUnknownPacksTaaThePlayerTurnedOffIsOff(@TempDir Path dir) throws IOException {
        Path pack = pack(dir.resolve("a"), "#define ENABLE_TAA\n", "");
        DlssPackOverrides.setEnabled(true);
        assertEquals("pack TAA unknown (ENABLE_TAA)", dlss(pack).status());
        Files.writeString(dir.resolve("a/Pack.txt"), "ENABLE_TAA=false\n");
        assertEquals("pack TAA off (ENABLE_TAA)", dlss(pack).status());
        Path negated = pack(dir.resolve("b"), "//#define NO_TAA\n", "");
        assertEquals("pack TAA unknown (NO_TAA)", dlss(negated).status(), "off means the TAA runs");
        Path mixed = pack(dir.resolve("c"), "#define ENABLE_TAA\n#define TAA_STRENGTH 1 //[0 1]\n", "");
        Files.writeString(dir.resolve("c/Pack.txt"), "ENABLE_TAA=false\n");
        DlssPackOverrides.Overrides dlss = dlss(mixed);
        assertEquals("pack TAA unknown (TAA_STRENGTH)", dlss.status());
        assertEquals("TAA_STRENGTH=1", dlss.describe());
    }

    @Test
    void taaReadsFromAWordInTheName() {
        for (String name : List.of("TAA", "taaEnabled", "SELECTIVE_TAA", "TAAU_RENDER_SCALE", "TEMPORAL_FILTER_ENABLED",
                "TemporalAA", "TEMPORAL_REPROJECTION")) {
            assertTrue(DlssPackOverrides.temporalName(name), name);
        }
        for (String name : List.of("FXAA", "TEMPORAL_UPDATE_SPEED_AO", "SETTING_GI_TEMPORAL_REUSE_LIMIT",
                "TORCH_LIGHT_JITTER_SPEED", "SETTING_DENOISER_ACCUM", "CLOUDS_TEMPORAL_UPSCALING",
                "cloudTemporalUpscaleEnabled", "GI_TEMPORAL_FILTER", "VL_TEMPORAL_UPSCALING", "SSR_TEMPORAL_FILTER")) {
            assertFalse(DlssPackOverrides.temporalName(name), name);
        }
    }

    /** A label reads as TAA by the word TAA, or by a temporal filter's words for no other effect. */
    @Test
    void anotherEffectsTemporalFilterIsNotTaa(@TempDir Path dir) throws IOException {
        Path pack = pack(dir, "#define cloudTemporalUpscaleEnabled\n#define CTU\n#define SMOOTHING\n#define FIX\n", "");
        Files.createDirectories(pack.resolve("shaders/lang"));
        Files.writeString(pack.resolve("shaders/lang/en_us.lang"), """
                option.cloudTemporalUpscaleEnabled=Temporal Upscaling
                option.CTU=Cloud Temporal Upscaling
                option.SMOOTHING=Temporal Filter
                option.FIX=TAA (less shadow flicker)
                """);
        assertEquals(Set.of("SMOOTHING", "FIX"), DlssPackOverrides.temporalOptions(
                ShaderPackOptions.load(pack.resolve("shaders"), Map.of())));
    }

    /** A page no link reaches is hidden, as are the settings on it. */
    @Test
    void onlyPagesALinkReachesAreShown(@TempDir Path dir) throws IOException {
        Path pack = pack(dir, "#define ENABLE_TAA\n#define TAA_SHARPEN\n",
                "screen=[PAGE]\nscreen.PAGE=ENABLE_TAA\nscreen.ORPHAN=TAA_SHARPEN\n");
        assertEquals(Set.of("ENABLE_TAA"), DlssPackOverrides.temporalOptions(
                ShaderPackOptions.load(pack.resolve("shaders"), Map.of())));
    }

    /** Kappa's TAAU has no setting that drops its history, so a patch of its resample returns the frame's pixel. */
    @Test
    void kappasHistoryIsPatchedOutOfTheStagedCopy(@TempDir Path dir) throws IOException {
        Path pack = pack(dir.resolve("a"), "#define taaEnabled\n#define TAAU_FXAA_PostPass\n"
                + "#define ResolutionScale 0.75 //[0.5 0.75 1.0]\n", "");
        Path temporal = Files.createDirectories(pack.resolve("shaders/program/post")).resolve("temporal.fsh");
        String history = """
                #define taaBlendWeight 0.05 //[0.05 0.50 1.00]
                vec3 resolved(vec2 AdjustedUV, float Exposure) {
                    vec4 SceneColor = TextureLanczosTonemapped(colortex0, AdjustedUV, Exposure);
                    if (saturate(HistoryUV) == HistoryUV) {
                        return mix(texture(colortex6, HistoryUV).rgb, SceneColor.rgb, 0.1);
                    }
                    return SceneColor.rgb;
                }
                """;
        Files.writeString(temporal, history);
        Files.createDirectories(pack.resolve("shaders/world0"));
        Files.writeString(pack.resolve("shaders/world0/composite5.fsh"),
                "#version 430\n#include \"/program/post/temporal.fsh\"\nvoid main() {}\n");
        DlssPackOverrides.setEnabled(true);
        try (PackSource.LoadResult loaded = PackSource.loadResult(pack)) {
            DlssPackOverrides.Overrides dlss = loaded.options().dlss();
            assertEquals("pack TAA off (Kappa)", dlss.status());
            assertTrue(dlss.describe().endsWith("patch /program/post/temporal.fsh"), dlss.describe());
            assertTrue(loaded.deviations().contains("DLSS_SOURCE_PATCHED:/program/post/temporal.fsh"),
                    "the conformance report names the file: " + loaded.deviations());
            String staged = Files.readString(loaded.shadersDir().resolve("program/post/temporal.fsh"));
            assertTrue(staged.contains("    vec4 SceneColor = vec4(InverseReinhard(saturate(texelFetch(colortex0, "
                    + "ivec2(uv * viewSize), 0).rgb)) / Exposure, 1.0); return SceneColor.rgb;\n"), staged);
            assertFalse(staged.contains("TextureLanczosTonemapped"));
            assertTrue(staged.contains("#define taaBlendWeight 1.00"), "over the option the same file declares");
        }
        assertEquals(history, Files.readString(temporal), "the player's pack is left alone");
        Files.writeString(temporal, history.replace("colortex0, AdjustedUV", "colortex0, uv"));
        assertEquals("pack TAA partial (Kappa)", dlss(pack).status(), "a version the patch misses");
    }

    /**
     * Complementary's TAA define also moves its noise each frame, so DLSS keeps it on with the jitter off and the one
     * history blend cut; a version the patch misses, or one without the jitter setting, keeps the off switch.
     */
    @Test
    void complementaryKeepsItsNoiseMovingWithItsBlendCut(@TempDir Path dir) throws IOException {
        Path pack = pack(dir.resolve("a"), "#define TAA_DEFINE -1 //[-1 0 1]\n#define TAA_JITTER 1 //[0 1 2 3]\n", "");
        Path composite = Files.createDirectories(pack.resolve("shaders/program")).resolve("composite6.glsl");
        String blend = """
                #ifdef TAA
                    z1 = texelFetch(depthtex1, texelCoord, 0).r;
                    DoTAA(color, temp, z1);
                #endif
                """;
        Files.writeString(composite, blend);
        Files.createDirectories(pack.resolve("shaders/world0"));
        Files.writeString(pack.resolve("shaders/world0/composite6.fsh"),
                "#version 120\n#include \"/settings.glsl\"\n#include \"/program/composite6.glsl\"\nvoid main() {}\n");
        DlssPackOverrides.setEnabled(true);
        try (PackSource.LoadResult loaded = PackSource.loadResult(pack)) {
            DlssPackOverrides.Overrides dlss = loaded.options().dlss();
            assertEquals("pack TAA off (Complementary)", dlss.status());
            assertEquals(Map.of("TAA_DEFINE", "1", "TAA_JITTER", "0"), dlss.options());
            assertEquals(Map.of("TAA_DEFINE", "0", "TAA_JITTER", "0"), dlss.shown(), "the screen reads its TAA as off");
            assertEquals("", dlss.lost());
            String staged = Files.readString(loaded.shadersDir().resolve("program/composite6.glsl"));
            assertEquals(blend.replace("DoTAA(color, temp, z1);", ";"), staged);
            assertTrue(Files.readString(loaded.shadersDir().resolve("settings.glsl"))
                    .contains("#define TAA_DEFINE 1 //"));
        }
        assertEquals(blend, Files.readString(composite), "the player's pack is left alone");

        Files.writeString(composite, blend.replace("color, temp, z1", "color, temp, depth"));
        DlssPackOverrides.Overrides missed = dlss(pack);
        assertEquals(Map.of("TAA_DEFINE", "0"), missed.options(), "a version the patch misses");
        assertEquals("pack TAA off (Complementary)", missed.status());
        assertEquals("/program/composite6.glsl lacks the line DLSS patches, so its noise holds still and its shadows "
                + "take the Low filter", missed.lost());
        assertTrue(missed.patches().isEmpty());

        Path noJitter = pack(dir.resolve("b"), "#define TAA_DEFINE -1 //[-1 0 1]\n#define TAA_JITTER 1 //[1 2 3]\n",
                "");
        Files.createDirectories(noJitter.resolve("shaders/program"));
        Files.writeString(noJitter.resolve("shaders/program/composite6.glsl"), blend);
        Files.createDirectories(noJitter.resolve("shaders/world0"));
        Files.writeString(noJitter.resolve("shaders/world0/composite6.fsh"),
                "#version 120\n#include \"/program/composite6.glsl\"\nvoid main() {}\n");
        DlssPackOverrides.Overrides unjittered = dlss(noJitter);
        assertEquals(Map.of("TAA_DEFINE", "0"), unjittered.options(), "a jitter it can't turn off");
        assertTrue(unjittered.lost().startsWith("the pack doesn't offer TAA_JITTER=0, so "), unjittered.lost());
    }

    /** Vanilla Plus keeps its TAA define for its noise, with taaOffset, its only jitter, read as zero. */
    @Test
    void aPreferredSwitchCanZeroTheJitterUniform(@TempDir Path dir) throws IOException {
        Path pack = pack(dir, "#define taaEnabled\n", "uniform.vec2.taaOffset = vec2(frameTimeCounter, 1.0)\n");
        Files.createDirectories(pack.resolve("shaders/program/post"));
        Files.writeString(pack.resolve("shaders/program/post/temporal.fsh"),
                "void main() {\n    sceneColor  = applyTAA(depth, sceneColor);\n}\n");
        Files.createDirectories(pack.resolve("shaders/world0"));
        Files.writeString(pack.resolve("shaders/world0/composite9.fsh"),
                "#version 430\n#include \"/program/post/temporal.fsh\"\n");
        DlssPackOverrides.setEnabled(true);
        DlssPackOverrides.Overrides dlss = dlss(pack);
        assertEquals("pack TAA off (Vanilla Plus)", dlss.status());
        assertEquals(Map.of("taaEnabled", "true"), dlss.options());
        assertEquals(Map.of("taaEnabled", "false"), dlss.shown());
        assertEquals(Set.of("taaOffset"), dlss.zeroedUniforms());
        String previous = System.setProperty("chimera.option.taaEnabled", "false");
        try {
            assertEquals("pack TAA off (Vanilla Plus)", dlss(pack).status(), "kept at the family's own value");
        } finally {
            if (previous == null) System.clearProperty("chimera.option.taaEnabled");
            else System.setProperty("chimera.option.taaEnabled", previous);
        }
        Files.writeString(pack.resolve("shaders/shaders.properties"), "uniform.vec2.packJitter = vec2(1.0, 1.0)\n");
        DlssPackOverrides.Overrides undeclared = dlss(pack);
        assertEquals(Map.of("taaEnabled", "false"), undeclared.options(), "without the uniform, it keeps its jitter");
        assertEquals(Set.of(), undeclared.zeroedUniforms());
        assertEquals("the pack doesn't declare the uniform taaOffset, so its noise holds still", undeclared.lost());
    }

    /** Bliss's local jitter tables move its sky and undo its jitter in solids, so it needs them as much as its own. */
    @Test
    void blissKeepsItsSwitchOffWhereItsLocalTablesDontMatch(@TempDir Path dir) throws IOException {
        Path shaders = pack(dir, "#define TAA\n#define TAA_UPSCALING\n", "").resolve("shaders");
        Files.createDirectories(shaders.resolve("lib"));
        Files.createDirectories(shaders.resolve("dimensions"));
        Files.createDirectories(shaders.resolve("world0"));
        Files.writeString(shaders.resolve("lib/TAA_jitter.glsl"),
                "const vec2[8] offsets = vec2[8](\n    vec2( 1.0, -3.0)/8.0,\n    vec2(-1.0,  3.0)/8.0);\n");
        Files.writeString(shaders.resolve("dimensions/composite5.fsh"), "void main() {\n    vec3 finalResult = "
                + "invTonemap(mix(tonemap(clampedframeHistory), tonemap(currentFrame), blendingFactor));\n}\n");
        Files.writeString(shaders.resolve("world0/composite5.fsh"),
                "#version 120\n#include \"/dimensions/composite5.fsh\"\n");
        Path sky = shaders.resolve("world0/gbuffers_skytextured.vsh");
        String skyText = "#version 120\n#include \"/lib/TAA_jitter.glsl\"\n"
                + "const vec2[8] offsets = vec2[8](%s,vec2(-1.,3.)/8.);\nvoid main() {}\n";
        Files.writeString(sky, skyText.formatted("vec2(1./8.,-3./8.)"));
        DlssPackOverrides.setEnabled(true);
        DlssPackOverrides.Overrides matched = dlss(shaders.getParent());
        assertEquals("true", matched.options().get("TAA"));
        assertEquals(3, matched.patches().size());
        Files.writeString(sky, skyText.formatted("vec2(0.125,-0.375)"));
        DlssPackOverrides.Overrides unmatched = dlss(shaders.getParent());
        assertEquals("false", unmatched.options().get("TAA"));
        assertEquals("no file holds the line DLSS patches once, so its noise holds still", unmatched.lost());
    }

    /**
     * A preferred patch reads the source as staging writes it, with the player's values and the family's on top, and
     * each reads the last one's result; an every-file patch takes each file holding its line, and an optional one
     * goes only where it finds its line.
     */
    @Test
    void aPreferredPatchReadsTheStagedSource(@TempDir Path dir) throws IOException {
        ShaderPackOptions pack = options(dir, "#define MODE 0 //[0 1]\n");
        assertEquals("/settings.glsl lacks the line DLSS patches", fit(pack, Map.of("MODE", "1"),
                List.of(patch("/settings.glsl", "#define MODE 0", "#define MODE 2"))).misfit(),
                "the value it sets rewrites the line");
        assertEquals("/settings.glsl lacks the line DLSS patches", fit(pack, Map.of(), List.of(
                patch("/settings.glsl", "MODE 0", "MODE 0 MODE 0"), patch("/settings.glsl", "MODE 0", "MODE 1")))
                .misfit(), "each patch reads the last one's result");
        DlssPackOverrides.Preferred.Fit every = fit(pack, Map.of(), List.of(patch("*", "void main()", "void run()")));
        assertEquals(List.of("/composite.fsh", "/composite.vsh"), every.patches().stream()
                .map(DlssPackOverrides.SourcePatch::file).toList());
        assertEquals("no file holds the line DLSS patches once", fit(pack, Map.of(), List.of(patch("*", "1", "2")))
                .misfit(), "a line one file holds twice, in #version 120 and vec4(1.0)");
        assertEquals("no file holds the line DLSS patches once", fit(pack, Map.of(), List.of(patch("*", "none", "")))
                .misfit());
        DlssPackOverrides.Preferred.Fit optional = fit(pack, Map.of(), List.of(),
                patch("/settings.glsl", "MODE 2", "MODE 1"), patch("/composite.fsh", "gl_FragColor", "colour"));
        assertEquals(null, optional.misfit());
        assertEquals(List.of(patch("/composite.fsh", "gl_FragColor", "colour")), optional.patches());
    }

    /** A family whose values turn its TAA off must say what its fallback loses, or the warning would end in null. */
    @Test
    void aFallbackSaysWhatItLoses() {
        DlssPackOverrides.Preferred silent = new DlssPackOverrides.Preferred(Map.of(), Set.of(), Set.of(), List.of(),
                List.of(), null);
        assertThrows(IllegalArgumentException.class, () -> new DlssPackOverrides.Family("x", options -> true,
                Map.of(), Set.of(), Set.of(), null, silent));
        assertEquals("its TAA remains", new DlssPackOverrides.Family("x", options -> true, Map.of(), Set.of(),
                Set.of(), "its TAA remains", silent).remains());
    }

    private static DlssPackOverrides.Preferred.Fit fit(ShaderPackOptions pack, Map<String, String> options,
                                                       List<DlssPackOverrides.SourcePatch> patches,
                                                       DlssPackOverrides.SourcePatch... optional) {
        return new DlssPackOverrides.Preferred(options, Set.of(), Set.of(), patches, List.of(optional), "x")
                .fit(pack, Map.of());
    }

    private static DlssPackOverrides.SourcePatch patch(String file, String anchor, String replacement) {
        return new DlssPackOverrides.SourcePatch(file, anchor, replacement);
    }

    /** A line that isn't there once is a version the patch wasn't written for, so it edits nothing. */
    @Test
    void aPatchEditsOnlyALineFoundOnce() {
        DlssPackOverrides.SourcePatch patch = new DlssPackOverrides.SourcePatch("/a.fsh", "history();", "none();");
        assertEquals("a();\nnone();\n", patch.applyTo("a();\nhistory();\n"));
        assertEquals(null, patch.applyTo("history();\nhistory();\n"));
        assertEquals(null, patch.applyTo("a();\n"));
        assertEquals(null, patch.applyTo(null), "no such file");
    }

    private static DlssPackOverrides.Overrides dlss(Path pack) {
        try (PackSource.LoadResult loaded = PackSource.loadResult(pack)) {
            return loaded.options().dlss();
        }
    }

    @Test
    void aZeroedCustomUniformReadsZero(@TempDir Path dir) throws IOException {
        Path pack = pack(dir, "#define taaEnabled\n#define TAAU_FXAA_PostPass\n"
                        + "#define ResolutionScale 0.75 //[0.5 0.75 1.0]\n",
                "uniform.vec2.taaOffset = vec2(frameTimeCounter, frameTimeCounter * 2.0)\n"
                        + "uniform.float.kept = frameTimeCounter\n");
        double[] off = taaOffset(pack);
        assertNotEquals(0.0, off[0], "the pack's own jitter without DLSS");
        DlssPackOverrides.setEnabled(true);
        double[] on = taaOffset(pack);
        assertEquals(0.0, on[0]);
        assertEquals(0.0, on[1]);
        assertEquals(3.0, on[2], "the other uniforms are left alone");
    }

    /** taaOffset's two components and kept, with every input at 3. */
    private static double[] taaOffset(Path pack) {
        try (PackSource.LoadResult loaded = PackSource.loadResult(pack)) {
            PackProbe.Analysis analysis = PackProbe.analyze(pack, loaded);
            PackRuntimeSettings settings = analysis.plan().runtimeSettings();
            PackRuntimeSettings.Session session = settings.newSession();
            settings.evaluate((name, component) -> 3.0, session, 0.05f);
            int offset = settings.indexOf("taaOffset");
            return new double[] {session.values()[offset], session.values()[offset + 1],
                    session.values()[settings.indexOf("kept")]};
        }
    }
}
