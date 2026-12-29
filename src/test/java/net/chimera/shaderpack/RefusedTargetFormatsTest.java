// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import net.chimera.testing.TestPacks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Packs on a device that can't blend signed normalized formats, as KosmicKrisp on a Mac. */
final class RefusedTargetFormatsTest {
    private static final Set<Integer> SNORM = Set.of(10, 17, 38, 71, 78, 92);
    private static final int RGBA16F = 97;
    private static final int RG32F = 103;
    private final PackDevice usual = PackDevice.current();

    @BeforeEach
    void refuse() {
        PackDevice.set(refusing(SNORM));
    }

    @AfterEach
    void restore() {
        PackDevice.set(usual);
    }

    private PackDevice refusing(Set<Integer> formats) {
        return usual.withTargetStandIns(IrisColorFormats.standIns(format -> !formats.contains(format)));
    }

    private static PackConfig.PackConfigData declaring(String token) {
        Path shaders = Path.of("shaders");
        return PackConfig.parse(List.of(new PackProgram("composite", "#version 120\nconst int colortex1Format = "
                + token + ";", shaders.resolve("composite.fsh"), null, null)), shaders);
    }

    /** As many channels as before, as a missing one reads 0, and an alpha that reads 1 where the pack has none. */
    @Test
    void eachGivesWayToAFloatWithItsChannels() {
        Map<String, Integer> expected = Map.of("R8_SNORM", 76, "RG8_SNORM", 83, "RGB8_SNORM", RGBA16F,
                "RGBA8_SNORM", RGBA16F, "R16_SNORM", 100, "RG16_SNORM", RG32F, "RGB16_SNORM", 109,
                "RGBA16_SNORM", 109);
        for (String token : IrisColorFormats.tokens()) {
            PackConfig.PackConfigData config = declaring(token);
            int plain = IrisColorFormats.of(token).vkFormat();
            assertEquals(expected.getOrDefault(token, plain), config.colortexFormats().get(1), token);
            assertEquals(IrisColorFormats.of(token).paddedAlpha(), config.paddedAlphaTargets().contains(1), token);
            assertEquals(token.contains("SNORM"), expected.containsKey(token), token + " is covered");
        }
        assertTrue(declaring("RGBA8_SNORM").deviations()
                .contains("POST_TARGET_FORMAT_APPROXIMATED:colortex1=RGBA8_SNORM->RGBA16F"));
        assertNull(IrisColorFormats.target("NOT_A_FORMAT"));
    }

    @Test
    void whatTheDeviceTakesStays() {
        PackDevice.set(refusing(Set.of(38)));
        assertEquals(RGBA16F, declaring("RGB8_SNORM").colortexFormats().get(1));
        assertEquals(17, declaring("RG8_SNORM").colortexFormats().get(1));
        assertEquals(Map.of(38, RGBA16F), PackDevice.current().withExtensions(List.of()).targetStandIns());
        PackDevice.set(usual);
        assertEquals(38, declaring("RGB8_SNORM").colortexFormats().get(1));
        assertTrue(usual.targetStandIns().isEmpty());
    }

    /** Reverie finds last frame's depth again by the step of 16 bits, which a half float is too coarse for. */
    @Test
    void sixteenBitsGoToHalfFloatsOnlyWithoutBetter() {
        assertEquals(Map.of(10, 76, 17, 83, 38, RGBA16F, 71, 100, 78, RG32F, 92, 109),
                IrisColorFormats.standIns(format -> !SNORM.contains(format)));
        assertEquals(Map.of(10, 76, 17, 83, 38, RGBA16F, 71, 76, 78, 83, 92, RGBA16F),
                IrisColorFormats.standIns(format -> !SNORM.contains(format) && format < 100));
    }

    private static Path pack(Path root) throws IOException {
        Path shaders = Files.createDirectories(root.resolve("shaders"));
        String formats = "/*\nconst int colortex4Format = RGB8_SNORM;\nconst int colortex5Format = RGBA8_SNORM;\n"
                + "const int shadowcolor0Format = RGBA8_SNORM;\n*/\n";
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), """
                #version 330 compatibility
                void main() { gl_Position = ftransform(); }
                """);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), """
                #version 330 compatibility
                /* RENDERTARGETS: 0,4 */
                layout(location = 0) out vec4 colour;
                layout(location = 1) out vec4 normal;
                void main() { colour = vec4(1.0); normal = vec4(-1.0, 0.0, 1.0, 1.0); }
                """);
        Files.writeString(shaders.resolve("shadow.vsh"), """
                #version 330 compatibility
                void main() { gl_Position = ftransform(); }
                """);
        Files.writeString(shaders.resolve("shadow.fsh"), """
                #version 330 compatibility
                void main() { gl_FragData[0] = vec4(-1.0); }
                """);
        Files.writeString(shaders.resolve("composite.fsh"), "#version 430 compatibility\n" + formats + """
                /* RENDERTARGETS: 0,4 */
                uniform sampler2D colortex4;
                uniform sampler2D shadowcolor0;
                layout(rgba8_snorm) uniform image2D colorimg5;
                layout(location = 0) out vec4 colour;
                layout(location = 1) out vec4 normal;
                void main() {
                    normal = texelFetch(colortex4, ivec2(gl_FragCoord.xy), 0);
                    imageStore(colorimg5, ivec2(gl_FragCoord.xy), normal);
                    colour = texelFetch(shadowcolor0, ivec2(0), 0);
                }
                """);
        Files.writeString(shaders.resolve("composite1.fsh"), """
                #version 330 compatibility
                uniform sampler2D colortex5;
                void main() {
                    /* RENDERTARGETS: 0 */
                    gl_FragData[0] = texelFetch(colortex5, ivec2(gl_FragCoord.xy), 0);
                }
                """);
        Files.writeString(shaders.resolve("composite1_a.csh"), """
                #version 430
                layout(local_size_x = 1) in;
                layout(rgba8_snorm) uniform image2D colorimg5;
                layout(rgba8_snorm) uniform image2D shadowcolorimg0;
                void main() {
                    imageStore(colorimg5, ivec2(gl_GlobalInvocationID.xy), imageLoad(shadowcolorimg0, ivec2(0)));
                }
                """);
        return shaders;
    }

    /** What is drawn to, sampled and stored to is one image, so its pipelines, passes and computes have to agree. */
    @Test
    void allOfAPackAgreesOnTheFormat(@TempDir Path root) throws IOException {
        Path shaders = pack(root);
        PackPlan plan = PackProbe.analyze(root).plan();
        PackTargetGraphPlan graph = PackTargetGraphPlan.build(plan.programs(), plan.config(), plan.resources(),
                1920, 1080, 8, 16384);
        assertEquals(RGBA16F, graph.target(4).format());
        assertTrue(graph.target(4).paddedAlpha());
        assertEquals(RGBA16F, graph.target(5).format());
        assertEquals(List.of(37, RGBA16F), plan.program("composite").targetPlan().outputFormats());
        assertArrayEquals(new int[]{37, RGBA16F},
                plan.program("gbuffers_terrain").geometryOutputPlan().outputFormatsArray());
        assertEquals(RGBA16F, plan.program("shadow").shadowAttachmentFormats().getFirst());
        assertEquals(List.of("rgba16f"), plan.advancedResources().graphicsImages("composite").stream()
                .map(PackAdvancedResourcePlan.GraphicsImageBinding::viewFormat).toList());
        for (String program : List.of("gbuffers_terrain", "shadow", "composite", "composite1")) {
            assertTrue(plan.program(program).executable(), program + ": " + plan.program(program).deviations());
        }
        assertEquals(List.of(), PackCompileTest.compilePrograms(root, PackProbe.analyze(root), name -> true));

        PassComputePlan.PassCompute compute = PassComputePlan.build(plan, shaders).compute("composite1_a");
        assertEquals(List.of("rgba16f", "rgba16f"), compute.bindings().stream()
                .map(PassComputePlan.Binding::format).toList(), compute.deviations().toString());
        assertFalse(compute.source().contains("snorm"), compute.source());
        assertNull(PackCompileTest.compileComputeValues(compute.source(), PassComputePlan.VALUES_BLOCK, Map.of()));
    }

    /** Only what the pack keeps in a refused format is planned otherwise. */
    @Test
    @Tag("packs")
    void complementaryPlansAllItsPasses() {
        PackPlan refused = PackProbe.analyze(TestPacks.complementary()).plan();
        PackDevice.set(usual);
        PackPlan plain = PackProbe.analyze(TestPacks.complementary()).plan();
        Set<Integer> swapped = new TreeSet<>();
        plain.config().colortexFormats().forEach((target, format) -> {
            int now = refused.config().colortexFormats().get(target);
            if (SNORM.contains(format)) {
                swapped.add(target);
                assertEquals(RGBA16F, now, "colortex" + target);
            } else {
                assertEquals(format, now, "colortex" + target);
            }
        });
        assertFalse(swapped.isEmpty(), "Complementary keeps something in a signed normalized format");
        int drawn = 0;
        for (PackProgramPlan program : refused.programs()) {
            List<Integer> slots = List.of();
            int[] formats = {};
            if (program.geometryOutputPlan() != null) {
                slots = program.geometryOutputPlan().targetSlots();
                formats = program.geometryOutputPlan().outputFormatsArray();
            } else if (program.targetPlan() != null && !program.targetPlan().shadowTargets()) {
                slots = program.targetPlan().targetSlots();
                formats = program.targetPlan().outputFormatsArray();
            }
            for (int i = 0; i < slots.size(); i++) {
                int target = slots.get(i);
                assertEquals(refused.config().colortexFormats().getOrDefault(target, PostTargetPlan.DEFAULT_FORMAT),
                        formats[i], program.name() + " draws to colortex" + target);
                if (swapped.contains(target)) drawn++;
            }
        }
        assertTrue(drawn > 0, "some program draws to one of them");
    }
}
