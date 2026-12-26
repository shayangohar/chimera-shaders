// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a pass compute's samplers read: pack textures and images, depth and shadow maps, in Iris's order. */
final class PassComputeSamplerTest {
    /** A sampler whose name is read only through a shadowing local is inactive in GL and binds nothing. */
    @Test
    void passComputesDropSamplersOnlyLocalsShadow(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("composite.fsh"), "#version 120\nconst int colortex2Format = RGBA16F;\n"
                + "uniform sampler2D colortex0;\n"
                + "void main() {\n/* RENDERTARGETS: 0 */\n gl_FragData[0] = texture2D(colortex0, vec2(0.5));\n}\n");
        Files.writeString(shaders.resolve("composite_a.csh"), """
                #version 430
                layout(local_size_x = 1) in;
                layout(rgba16f) uniform image2D colorimg2;
                uniform sampler2D specular;
                float shade(float light) {
                    float specular = light * 0.5;
                    return specular / (0.125 * specular + 1.0);
                }
                void main() { imageStore(colorimg2, ivec2(0), vec4(shade(1.0))); }
                """);
        PassComputePlan.PassCompute compute = PassComputePlan.build(PackProbe.analyze(root).plan(), shaders)
                .compute("composite_a");
        assertTrue(compute.supported(), compute.deviations().toString());
        assertEquals(List.of("colorimg2"), compute.bindings().stream().map(PassComputePlan.Binding::symbol).toList());
        String error = PackCompileTest.compileComputeValues(compute.source(), PassComputePlan.VALUES_BLOCK, Map.of());
        assertTrue(error == null, "the translated pass compute compiles: " + error + "\n" + compute.source());
    }

    /**
     * An unregistered sampler2D reads unit 0, where Iris binds colortex0 in a fullscreen pass's computes too;
     * a shadowcomp compute registers no colour target, so its sampler stays unserved.
     */
    @Test
    void anUnregisteredComputeSamplerReadsColortex0WhereIrisBindsIt(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("prepare.fsh"), "#version 120\nconst int colortex2Format = RGBA16F;\n"
                + "void main() {\n/* RENDERTARGETS: 2 */\n gl_FragData[0] = vec4(1.0);\n}\n");
        String reader = """
                #version 430
                layout(local_size_x = 1) in;
                const ivec3 workGroups = ivec3(1, 1, 1);
                layout(rgba16f) uniform image2D %s;
                uniform sampler2D lightmap;
                void main() { imageStore(%s, ivec2(0), texture(lightmap, vec2(0.0, 1.0))); }
                """;
        Files.writeString(shaders.resolve("prepare.csh"), reader.formatted("colorimg2", "colorimg2"));
        // a setup compute binds colortex0 to unit 0 too (IrisRenderingPipeline.createSetupComputes)
        Files.writeString(shaders.resolve("setup.csh"), reader.formatted("colorimg2", "colorimg2"));
        Files.writeString(shaders.resolve("shadowcomp.csh"), reader.formatted("shadowcolorimg0", "shadowcolorimg0"));
        // with colortex0 declared as well, both names read the one binding
        Files.writeString(shaders.resolve("composite.csh"), reader.formatted("colorimg2", "colorimg2")
                .replace("uniform sampler2D lightmap;", "uniform sampler2D colortex0;\nuniform sampler2D lightmap;")
                .replace("vec2(0.0, 1.0))", "vec2(0.0, 1.0)) + texture(colortex0, vec2(0.5))"));
        PassComputePlan computes = PassComputePlan.build(PackProbe.analyze(root).plan(), shaders);
        for (String name : List.of("prepare", "setup", "composite")) {
            PassComputePlan.PassCompute compute = computes.compute(name);
            assertTrue(compute.supported(), name + " " + compute.deviations());
            assertTrue(compute.deviations().contains("SAMPLER_UNIT0_COLORTEX0:lightmap"),
                    name + " " + compute.deviations());
            assertEquals(List.of(new PassComputePlan.Binding("colortex0", 1, PassComputePlan.Kind.TARGET_SAMPLER, 0,
                    null, null)), compute.bindings().stream()
                    .filter(binding -> binding.kind() == PassComputePlan.Kind.TARGET_SAMPLER).toList(), name);
            String error = PackCompileTest.compileComputeValues(compute.source(), PassComputePlan.VALUES_BLOCK,
                    Map.of());
            assertTrue(error == null, name + " compiles: " + error + "\n" + compute.source());
        }
        PassComputePlan.PassCompute shadowcomp = computes.compute("shadowcomp");
        assertTrue(shadowcomp.deviations().contains("PASS_COMPUTE_SAMPLER_UNSUPPORTED:lightmap"),
                shadowcomp.deviations().toString());
    }

    /**
     * With HIGHER_SHADOWCOLOR Iris creates any of eight shadowcolor targets a compute names, so one no program
     * names is still served rather than reading unit 0.
     */
    @Test
    void aComputeShadowColorNoProgramNamesIsNotUnitZero(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("shaders.properties"), "iris.features.required=HIGHER_SHADOWCOLOR\n");
        Files.writeString(shaders.resolve("composite.fsh"), "#version 120\nconst int colortex2Format = RGBA16F;\n"
                + "void main() {\n/* RENDERTARGETS: 2 */\n gl_FragData[0] = vec4(1.0);\n}\n");
        Files.writeString(shaders.resolve("composite.csh"), """
                #version 430
                layout(local_size_x = 1) in;
                const ivec3 workGroups = ivec3(1, 1, 1);
                layout(rgba16f) uniform image2D colorimg2;
                uniform sampler2D shadowcolor6;
                void main() { imageStore(colorimg2, ivec2(0), texture(shadowcolor6, vec2(0.5))); }
                """);
        PassComputePlan.PassCompute compute = PassComputePlan.build(PackProbe.analyze(root).plan(), shaders)
                .compute("composite");
        assertTrue(compute.supported(), compute.deviations().toString());
        assertTrue(compute.deviations().stream().noneMatch(value -> value.startsWith("SAMPLER_UNIT0")),
                compute.deviations().toString());
        assertTrue(compute.bindings().stream().anyMatch(binding -> binding.symbol().equals("shadowcolor6")
                && binding.kind() == PassComputePlan.Kind.SHADOW_COLOR), compute.bindings().toString());
    }

    /** The atlas is the game's texture by name, as any other, not what the draw before the pass had bound. */
    @Test
    void aComputeReadsTheBlockAtlas(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("shaders.properties"),
                "texture.composite.shadowtex0 = minecraft:textures/atlas/blocks.png\n");
        Files.writeString(shaders.resolve("composite.fsh"), "#version 120\nconst int colortex2Format = RGBA16F;\n"
                + "void main() {\n/* RENDERTARGETS: 2 */\n gl_FragData[0] = vec4(1.0);\n}\n");
        Files.writeString(shaders.resolve("composite.csh"), """
                #version 430
                layout(local_size_x = 1) in;
                const ivec3 workGroups = ivec3(1, 1, 1);
                layout(rgba16f) uniform image2D colorimg2;
                uniform sampler2D shadowtex0;
                void main() { imageStore(colorimg2, ivec2(0), textureLod(shadowtex0, vec2(0.5), 0.0)); }
                """);
        PackPlan plan = PackProbe.analyze(root).plan();
        PassComputePlan.PassCompute compute = PassComputePlan.build(plan, shaders).compute("composite");
        assertEquals(List.of(
                new PassComputePlan.Binding("colorimg2", 0, PassComputePlan.Kind.TARGET_IMAGE, 2, "rgba16f", null),
                new PassComputePlan.Binding("shadowtex0", 1, PassComputePlan.Kind.TEXTURE, -1, null,
                        "texture.composite.shadowtex0")), compute.bindings(), compute.deviations().toString());
        assertEquals(PackResourceStatus.GAME_RESOURCE, compute.textures().get(0).status());
    }

    /** Iris compiles this in GL, which leaves the unread sampler inactive; a shadowcomp has no specular to bind. */
    @Test
    void aMemberNamedLikeASamplerReadsNone(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("composite.fsh"),
                "#version 120\nvoid main() { gl_FragColor = vec4(1.0); }\n");
        Files.writeString(shaders.resolve("shadowcomp1.csh"), """
                #version 430
                layout(local_size_x = 1) in;
                const ivec3 workGroups = ivec3(1, 1, 1);
                layout(rgba8) uniform image2D shadowcolorimg0;
                uniform sampler2D specular;
                struct Hit { vec4 specular; };
                void main() {
                    Hit hit = Hit(vec4(1.0));
                    imageStore(shadowcolorimg0, ivec2(0), hit.specular);
                }
                """);
        PassComputePlan.PassCompute compute = PassComputePlan.build(PackProbe.analyze(root).plan(), shaders)
                .compute("shadowcomp1");
        assertTrue(compute.supported(), compute.deviations().toString());
        assertEquals(List.of(), compute.textures());
    }

    /**
     * Iris binds a pass's computes as its program (CompositeRenderer.createComputes), so a target an earlier
     * pass wrote wins over the stage's texture of that name.
     */
    @Test
    void passComputesBindPackTextures(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("shaders.properties"), """
                customTexture.lut = lut.dat TEXTURE_3D RGBA8 2 2 2 RGBA UNSIGNED_BYTE
                texture.composite.colortex5 = blue.png
                """);
        Files.write(shaders.resolve("lut.dat"), new byte[32]);
        Files.write(shaders.resolve("blue.png"), new byte[] {1});
        for (String pass : List.of("composite", "composite1")) {
            String target = pass.equals("composite") ? "0" : "5";
            Files.writeString(shaders.resolve(pass + ".fsh"), "#version 120\nconst int colortex4Format = RGBA16F;\n"
                    + "uniform sampler2D colortex0;\n"
                    + "void main() {\n/* RENDERTARGETS: " + target + " */\n"
                    + " gl_FragData[0] = texture2D(colortex0, vec2(0.5));\n}\n");
        }
        String compute = """
                #version 430
                layout(local_size_x = 8, local_size_y = 8) in;
                layout(rgba16f) uniform image2D colorimg4;
                uniform sampler3D lut;
                uniform sampler2D colortex5;
                uniform sampler2D noisetex;
                // Vulkan GLSL reserves 'sampler'; Reverie's prepare computes name a parameter so.
                vec4 centre(sampler2D sampler) { return texture(sampler, vec2(0.5)); }
                void main() {
                    vec4 value = texture(lut, vec3(0.5)) + centre(colortex5) + texture(noisetex, vec2(0.5));
                    imageStore(colorimg4, ivec2(gl_GlobalInvocationID.xy), value);
                }
                """;
        Files.writeString(shaders.resolve("composite_a.csh"), compute);
        Files.writeString(shaders.resolve("composite2_a.csh"), compute);
        PassComputePlan computes = PassComputePlan.build(PackProbe.analyze(root).plan(), shaders);
        PassComputePlan.PassCompute early = computes.compute("composite_a");
        assertEquals(List.of(
                new PassComputePlan.Binding("colorimg4", 0, PassComputePlan.Kind.TARGET_IMAGE, 4, "rgba16f", null),
                new PassComputePlan.Binding("lut", 1, PassComputePlan.Kind.TEXTURE, -1, null, "customTexture.lut"),
                new PassComputePlan.Binding("colortex5", 2, PassComputePlan.Kind.TEXTURE, -1, null,
                        "texture.composite.colortex5"),
                new PassComputePlan.Binding("noisetex", 3, PassComputePlan.Kind.TEXTURE, -1, null, "noisetex")),
                early.bindings(), early.deviations().toString());
        assertEquals(List.of(PackResourceKind.RAW_TEXTURE, PackResourceKind.PACK_TEXTURE, PackResourceKind.NOISE),
                early.textures().stream().map(PackResourceBinding::kind).toList());
        assertEquals(new PassComputePlan.Binding("colortex5", 2, PassComputePlan.Kind.TARGET_SAMPLER, 5, null, null),
                computes.compute("composite2_a").bindings().get(2), "composite1 wrote colortex5 before composite2");
        String error = PackCompileTest.compileComputeValues(early.source(), PassComputePlan.VALUES_BLOCK, Map.of());
        assertTrue(error == null, "the translated pass compute compiles: " + error + "\n" + early.source());
    }

    /**
     * Iris gives a compute that reads shadow samplers the shadow maps (IrisSamplers.addShadowSamplers), with
     * shadow as shadowtex1 where watershadow is active.
     */
    @Test
    void passComputesReadShadowMaps(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("shaders.properties"),
                "iris.features.required=SEPARATE_HARDWARE_SAMPLERS\n");
        Files.writeString(shaders.resolve("composite.fsh"), "#version 120\nconst int colortex2Format = RGBA16F;\n"
                + "uniform sampler2D colortex0;\n"
                + "const bool shadowHardwareFiltering1 = true;\n"
                + "void main() {\n/* RENDERTARGETS: 0 */\n gl_FragData[0] = texture2D(colortex0, vec2(0.5));\n}\n");
        Files.writeString(shaders.resolve("composite_a.csh"), """
                #version 430
                layout(local_size_x = 1) in;
                layout(rgba16f) uniform image2D colorimg2;
                uniform sampler2D shadowtex0;
                uniform sampler2DShadow shadowtex1HW;
                uniform sampler2D shadowcolor0;
                uniform sampler2D shadow;
                uniform sampler2D watershadow;
                void main() {
                    vec4 value = texture(shadowtex0, vec2(0.5)) + texture(shadowcolor0, vec2(0.5))
                            + vec4(texture(shadowtex1HW, vec3(0.5))) + texture(shadow, vec2(0.5))
                            + texture(watershadow, vec2(0.5)) + shadow2D(shadowtex1HW, vec3(0.5)).x;
                    imageStore(colorimg2, ivec2(0), value);
                }
                """);
        PassComputePlan.PassCompute compute = PassComputePlan.build(PackProbe.analyze(root).plan(), shaders)
                .compute("composite_a");
        assertEquals(List.of(
                new PassComputePlan.Binding("colorimg2", 0, PassComputePlan.Kind.TARGET_IMAGE, 2, "rgba16f", null),
                new PassComputePlan.Binding("shadowtex0", 1, PassComputePlan.Kind.SHADOW_DEPTH, -1, null,
                        "shadowtex0"),
                new PassComputePlan.Binding("shadowtex1HW", 2, PassComputePlan.Kind.SHADOW_COMPARE, -1, null,
                        "shadowtex1"),
                new PassComputePlan.Binding("shadowcolor0", 3, PassComputePlan.Kind.SHADOW_COLOR, -1, null,
                        "shadowcolor0"),
                new PassComputePlan.Binding("shadow", 4, PassComputePlan.Kind.SHADOW_DEPTH, -1, null, "shadowtex1"),
                new PassComputePlan.Binding("watershadow", 5, PassComputePlan.Kind.SHADOW_DEPTH, -1, null,
                        "shadowtex0")),
                compute.bindings(), compute.deviations().toString());
        String error = PackCompileTest.compileComputeValues(compute.source(), PassComputePlan.VALUES_BLOCK, Map.of());
        assertTrue(error == null, "the translated pass compute compiles: " + error + "\n" + compute.source());

        // without SEPARATE_HARDWARE_SAMPLERS Iris registers no shadowtex1HW (IrisSamplers.addShadowSamplers)
        Files.writeString(shaders.resolve("shaders.properties"), "");
        PassComputePlan.PassCompute legacy = PassComputePlan.build(PackProbe.analyze(root).plan(), shaders)
                .compute("composite_a");
        assertTrue(legacy == null || legacy.bindings().stream().noneMatch(binding -> binding.symbol()
                .equals("shadowtex1HW") && binding.kind() == PassComputePlan.Kind.SHADOW_COMPARE),
                String.valueOf(legacy));
    }

    /**
     * Iris registers custom images after customTexture entries, so an image's sampler keeps its name; a
     * texture.stage entry overrides both through the sampler interceptor.
     */
    @Test
    void imageSamplerPrecedence(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("shaders.properties"), """
                image.imgA = samA RGBA RGBA16F HALF_FLOAT false true 1.0 1.0
                image.imgB = samB RGBA RGBA16F HALF_FLOAT false true 1.0 1.0
                customTexture.samA = blue.png
                texture.composite.samB = blue.png
                """);
        Files.write(shaders.resolve("blue.png"), new byte[] {1});
        Files.writeString(shaders.resolve("composite.fsh"), "#version 120\nconst int colortex2Format = RGBA16F;\n"
                + "uniform sampler2D samA;\n"
                + "void main() {\n/* RENDERTARGETS: 0 */\n gl_FragData[0] = texture2D(samA, vec2(0.5));\n}\n");
        Files.writeString(shaders.resolve("composite_a.csh"), """
                #version 430
                layout(local_size_x = 1) in;
                layout(rgba16f) uniform image2D colorimg2;
                uniform sampler2D samA;
                uniform sampler2D samB;
                void main() { imageStore(colorimg2, ivec2(0), texture(samA, vec2(0.5)) + texture(samB, vec2(0.5))); }
                """);
        PackPlan plan = PackProbe.analyze(root).plan();
        PassComputePlan.PassCompute compute = PassComputePlan.build(plan, shaders).compute("composite_a");
        assertEquals(List.of(
                new PassComputePlan.Binding("colorimg2", 0, PassComputePlan.Kind.TARGET_IMAGE, 2, "rgba16f", null),
                new PassComputePlan.Binding("samA", 1, PassComputePlan.Kind.PACK_IMAGE_SAMPLER, -1, null, "imgA"),
                new PassComputePlan.Binding("samB", 2, PassComputePlan.Kind.TEXTURE, -1, null,
                        "texture.composite.samB")),
                compute.bindings(), compute.deviations().toString());
        assertEquals(PackResourceKind.ADVANCED_IMAGE, plan.resources().binding("composite", "samA").kind(),
                "the program's samA reads the image too");
    }

    /**
     * The last registration of a name is what it reads, in an order each renderer sets
     * (IrisSamplerOrder): a post program or any compute registers noise after images, the final
     * program its customTexture entries after images, and a world program images after noise.
     */
    @Test
    void samplerRegistrationOrder(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("shaders.properties"), """
                image.imgA = samA RGBA RGBA16F HALF_FLOAT false true 1.0 1.0
                image.imgN = noisetex RGBA RGBA16F HALF_FLOAT false true 1.0 1.0
                customTexture.samA = blue.png
                """);
        Files.write(shaders.resolve("blue.png"), new byte[] {1});
        String post = "#version 120\nuniform sampler2D samA;\nuniform sampler2D noisetex;\nvoid main() {\n"
                + "/* RENDERTARGETS: 0 */\n gl_FragData[0] = texture2D(samA, vec2(0.5))"
                + " + texture2D(noisetex, vec2(0.5));\n}\n";
        Files.writeString(shaders.resolve("composite.fsh"), post);
        Files.writeString(shaders.resolve("final.fsh"), post);
        Files.writeString(shaders.resolve("composite_a.csh"), """
                #version 430
                layout(local_size_x = 1) in;
                layout(rgba16f) uniform image2D colorimg2;
                uniform sampler2D samA;
                uniform sampler2D noisetex;
                void main() {
                    imageStore(colorimg2, ivec2(0), texture(samA, vec2(0.5)) + texture(noisetex, vec2(0.5)));
                }
                """);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), "#version 120\nvarying vec2 uv;\n"
                + "void main() {\n gl_Position = ftransform();\n uv = gl_MultiTexCoord0.xy;\n}\n");
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), "#version 120\nuniform sampler2D noisetex;\n"
                + "varying vec2 uv;\nvoid main() {\n/* DRAWBUFFERS:0 */\n"
                + " gl_FragData[0] = texture2D(noisetex, uv);\n}\n");
        PackPlan plan = PackProbe.analyze(root).plan();
        assertEquals(PackResourceKind.ADVANCED_IMAGE, plan.resources().binding("composite", "samA").kind());
        assertEquals(PackResourceKind.NOISE, plan.resources().binding("composite", "noisetex").kind());
        assertEquals(PackResourceKind.PACK_TEXTURE, plan.resources().binding("final", "samA").kind());
        assertEquals(PackResourceKind.ADVANCED_IMAGE, plan.resources().binding("gbuffers_terrain", "noisetex").kind());
        PassComputePlan.PassCompute compute = PassComputePlan.build(plan, shaders).compute("composite_a");
        Map<String, PassComputePlan.Kind> kinds = new TreeMap<>();
        compute.bindings().forEach(binding -> kinds.put(binding.symbol(), binding.kind()));
        assertEquals(PassComputePlan.Kind.PACK_IMAGE_SAMPLER, kinds.get("samA"), compute.deviations().toString());
        assertEquals(PassComputePlan.Kind.TEXTURE, kinds.get("noisetex"), compute.deviations().toString());
    }

    /** Iris registers gdepthtex with depthtex0 for a composite program and its computes (addCompositeSamplers). */
    @Test
    void gdepthtexReadsDepthtex0InPostPassesAndComputes(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("composite.fsh"), "#version 120\nconst int colortex2Format = RGBA16F;\n"
                + "uniform sampler2D gdepthtex;\n"
                + "void main() {\n/* RENDERTARGETS: 0 */\n gl_FragData[0] = texture2D(gdepthtex, vec2(0.5));\n}\n");
        Files.writeString(shaders.resolve("composite_a.csh"), """
                #version 430
                layout(local_size_x = 1) in;
                layout(rgba16f) uniform image2D colorimg2;
                uniform sampler2D gdepthtex;
                uniform sampler2D depthtex0;
                void main() {
                    imageStore(colorimg2, ivec2(0), texture(gdepthtex, vec2(0.5)) + texture(depthtex0, vec2(0.5)));
                }
                """);
        PackProbe.Analysis analysis = PackProbe.analyze(root);
        ConformanceReport.ProgramReport composite = analysis.report().program("composite");
        assertTrue(analysis.plan().shouldAttempt("composite")
                && composite.deviations().contains("STANDARD_RESOURCE_ALIAS:gdepthtex:depthtex0"),
                composite.deviations().toString());
        PassComputePlan.PassCompute compute = PassComputePlan.build(analysis.plan(), shaders).compute("composite_a");
        assertEquals(List.of(
                new PassComputePlan.Binding("colorimg2", 0, PassComputePlan.Kind.TARGET_IMAGE, 2, "rgba16f", null),
                new PassComputePlan.Binding("depthtex0", 1, PassComputePlan.Kind.DEPTH, -1, null, "depthtex0")),
                compute.bindings(), compute.deviations().toString());
    }

    /**
     * A stage texture of gdepthtex replaces depthtex0 where Iris registers the two names together, not in a
     * world program. A gdepthtex nothing reads is no alias to report.
     */
    @Test
    void aGdepthtexStageTextureReplacesDepthtex0WhereIrisRegistersBoth(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("shaders.properties"), """
                texture.composite.gdepthtex = red.png
                """);
        Files.write(shaders.resolve("red.png"), new byte[] {1});
        Files.writeString(shaders.resolve("composite.fsh"), "#version 120\nuniform sampler2D depthtex0;\n"
                + "void main() {\n/* RENDERTARGETS: 0 */\n gl_FragData[0] = texture2D(depthtex0, vec2(0.5));\n}\n");
        Files.writeString(shaders.resolve("composite1.fsh"), "#version 120\nuniform sampler2D gdepthtex;\n"
                + "uniform sampler2D colortex0;\n"
                + "void main() {\n/* RENDERTARGETS: 0 */\n gl_FragData[0] = texture2D(colortex0, vec2(0.5));\n}\n");
        PackProbe.Analysis analysis = PackProbe.analyze(root);
        assertEquals("red.png", analysis.plan().resources().binding("composite", "depthtex0").source());
        assertEquals(List.of("depthtex0"), IrisSamplerOrder.WORLD.names("depthtex0"));
        assertEquals(List.of("gdepthtex", "depthtex0"), IrisSamplerOrder.SETUP.names("depthtex0"));
        List<String> unread = analysis.report().program("composite1").deviations();
        assertTrue(!unread.contains("STANDARD_RESOURCE_ALIAS:gdepthtex:depthtex0"), unread.toString());
    }

    /**
     * A stage texture on a depth name makes it the pack's texture, so the graph copies no depth snapshot for
     * it; a colour alias such as gaux3 still counts as its target's read.
     */
    @Test
    void aStageTextureOnADepthNameIsNoFrameInput(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("shaders.properties"), """
                texture.prepare.depthtex1 = minecraft:textures/environment/clouds.png
                """);
        Files.writeString(shaders.resolve("prepare.fsh"), "#version 120\nuniform sampler2D depthtex1;\n"
                + "void main() {\n/* RENDERTARGETS: 6 */\n gl_FragData[0] = texture2D(depthtex1, vec2(0.5));\n}\n");
        Files.writeString(shaders.resolve("prepare2.fsh"), "#version 120\nuniform sampler2D gaux3;\n"
                + "void main() {\n/* RENDERTARGETS: 7 */\n gl_FragData[0] = texture2D(gaux3, vec2(0.5));\n}\n");
        PackProbe.Analysis analysis = PackProbe.analyze(root);
        PackResourcePlan resources = analysis.plan().resources();
        assertTrue(resources.frameResource("prepare", "depthtex1") == null,
                resources.bindings("prepare").toString());
        assertEquals("colortex6", resources.frameResource("prepare2", "gaux3"));
        PackTargetGraphPlan graph = PackTargetGraphPlan.build(analysis.plan().programs(), analysis.config(),
                resources, 1920, 1080, 8, 16384);
        assertTrue(!graph.depth().depthtex1(), "a stage texture's depth name is no snapshot");
        assertEquals(List.of(6), graph.step("prepare2").readTargets());
    }

    /**
     * Iris reads {@code texture.<stage>.<sampler>} for its seven texture stages only (TextureStage.parse) and
     * ignores any other scope, shadow included. A known stage replaces noisetex.
     */
    @Test
    void stageTexturesNameAnIrisStage(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("shaders.properties"), """
                texture.composite1.samA = red.png
                texture.*.samA = red.png
                texture.composite.noisetex = red.png
                """);
        Files.write(shaders.resolve("red.png"), new byte[] {1});
        Files.writeString(shaders.resolve("composite1.fsh"), "#version 120\nuniform sampler2D samA;\n"
                + "uniform sampler2D noisetex;\nvoid main() {\n/* RENDERTARGETS: 0 */\n"
                + " gl_FragData[0] = texture2D(samA, vec2(0.5)) + texture2D(noisetex, vec2(0.5));\n}\n");
        PackPlan plan = PackProbe.analyze(root).plan();
        // with no texture of its own, samA is a sampler Iris does not serve, so it reads colortex0
        assertTrue(plan.resources().binding("composite1", "samA") == null
                && plan.program("composite1").deviations().contains("SAMPLER_UNIT0_COLORTEX0:samA"),
                plan.resources().bindings("composite1").toString());
        assertEquals("red.png", plan.resources().binding("composite1", "noisetex").source());
        assertTrue(plan.settings().deviations().containsAll(List.of("TEXTURE_STAGE_UNKNOWN:texture.composite1.samA",
                "TEXTURE_STAGE_UNKNOWN:texture.*.samA")), plan.settings().deviations().toString());
    }

    /** A stage texture replaces only what Iris registers through the sampler interceptor, which differs by program. */
    @Test
    void stageTexturesReplaceOnlyInterceptedRegistrations(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("shaders.properties"), """
                customTexture.samC = blue.png
                texture.composite.samC = red.png
                texture.gbuffers.samC = red.png
                texture.gbuffers.normals = red.png
                """);
        Files.write(shaders.resolve("blue.png"), new byte[] {1});
        Files.write(shaders.resolve("red.png"), new byte[] {1});
        Files.writeString(shaders.resolve("composite.fsh"), "#version 120\nuniform sampler2D samC;\n"
                + "void main() {\n/* RENDERTARGETS: 0 */\n gl_FragData[0] = texture2D(samC, vec2(0.5));\n}\n");
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), "#version 120\nvarying vec2 uv;\n"
                + "void main() {\n gl_Position = ftransform();\n uv = gl_MultiTexCoord0.xy;\n}\n");
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), "#version 120\nuniform sampler2D samC;\n"
                + "uniform sampler2D normals;\nvarying vec2 uv;\nvoid main() {\n/* DRAWBUFFERS:0 */\n"
                + " gl_FragData[0] = texture2D(samC, uv) + texture2D(normals, uv);\n}\n");
        PackResourcePlan resources = PackProbe.analyze(root).plan().resources();
        assertEquals("blue.png", resources.binding("composite", "samC").source());
        assertEquals("red.png", resources.binding("gbuffers_terrain", "samC").source());
        assertTrue(!"red.png".equals(resources.binding("gbuffers_terrain", "normals").source()),
                resources.binding("gbuffers_terrain", "normals").toString());
    }

    /**
     * Iris gives a pass's computes its program's depth samplers, so the target graph keeps a snapshot only a
     * compute reads.
     */
    @Test
    void passComputesReadDepth(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("composite.fsh"), "#version 120\nconst int colortex3Format = RGBA16F;\n"
                + "uniform sampler2D colortex0;\n"
                + "void main() {\n/* RENDERTARGETS: 0 */\n gl_FragData[0] = texture2D(colortex0, vec2(0.5));\n}\n");
        Files.writeString(shaders.resolve("deferred4_a.csh"), """
                #version 430
                layout(local_size_x = 8, local_size_y = 8) in;
                layout(rgba16f) uniform image2D colorimg3;
                uniform sampler2D depthtex0;
                uniform sampler2D depthtex1;
                void main() {
                    ivec2 texel = ivec2(gl_GlobalInvocationID.xy);
                    float depth = texelFetch(depthtex0, texel, 0).r - texelFetch(depthtex1, texel, 0).r;
                    imageStore(colorimg3, texel, vec4(depth));
                }
                """);
        PackPlan plan = PackProbe.analyze(root).plan();
        PassComputePlan.PassCompute compute = PassComputePlan.build(plan, shaders).compute("deferred4_a");
        assertEquals(List.of(
                new PassComputePlan.Binding("colorimg3", 0, PassComputePlan.Kind.TARGET_IMAGE, 3, "rgba16f", null),
                new PassComputePlan.Binding("depthtex0", 1, PassComputePlan.Kind.DEPTH, -1, null, "depthtex0"),
                new PassComputePlan.Binding("depthtex1", 2, PassComputePlan.Kind.DEPTH, -1, null, "depthtex1")),
                compute.bindings(), compute.deviations().toString());
        PackTargetGraphPlan.Limits limits = new PackTargetGraphPlan.Limits(64, 64, 8, 4096);
        PackTargetGraphPlan graph = PackTargetGraphPlan.build(plan.activePrograms(), plan.config(), plan.resources(),
                limits, PackTargetGraphPlan.ComputeUse.NONE);
        assertEquals(Set.of(), graph.depth().names(), "no program reads depth");
        assertTrue(graph.targets().stream().noneMatch(target -> target.index() == 3), "no program uses colortex3");
        // Iris creates a target a compute names (IrisImages.addRenderTargetImages: createIfUnsure)
        PackTargetGraphPlan used = PackTargetGraphPlan.build(plan.activePrograms(), plan.config(), plan.resources(),
                limits, new PackTargetGraphPlan.ComputeUse(Set.of(3), Set.of("depthtex0", "depthtex1")));
        assertEquals(Set.of("depthtex0", "depthtex1"), used.depth().names());
        assertTrue(used.targets().stream().anyMatch(target -> target.index() == 3), used.targets().toString());
        assertTrue(used.deviations().contains("DEPTH_COPY_GRAPH_APPLIED"), used.deviations().toString());
        String error = PackCompileTest.compileComputeValues(compute.source(), PassComputePlan.VALUES_BLOCK, Map.of());
        assertTrue(error == null, "the translated pass compute compiles: " + error + "\n" + compute.source());
    }
}
