// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.engine_room.flywheel.api.instance.InstanceType;
import dev.engine_room.flywheel.api.layout.FloatRepr;
import dev.engine_room.flywheel.api.layout.IntegerRepr;
import dev.engine_room.flywheel.api.layout.Layout;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import net.chimera.flywheel.Fixtures.ShapedType;
import net.chimera.flywheel.ProgramKey.Context;
import net.chimera.flywheel.chain.ChainInstance;
import net.chimera.render.shader.GlslCompiler;
import net.chimera.shaderpack.ObjectMotionOutput;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;

/** Mods' Flywheel shaders, wrapped in Chimera's internals, are valid Vulkan GLSL. */
final class ShaderAssemblyTest {
    private static final ResourceLocation DEFAULT_VERTEX = flywheel("material/default.vert");
    private static final ResourceLocation DEFAULT_FRAGMENT = flywheel("material/default.frag");
    private static final ResourceLocation LINEAR_FOG = flywheel("fog/linear.glsl");
    private static final ResourceLocation NO_CUTOUT = flywheel("cutout/off.glsl");
    private static final ResourceLocation EMBEDDED_LIGHT = flywheel("light/smooth_when_embedded.glsl");

    private static ResourceLocation flywheel(String path) {
        return ResourceLocation.fromNamespaceAndPath("flywheel", path);
    }

    private static InstanceType<?> type(String vertexShader, Layouts layout) {
        return new ShapedType(layout.build(), ResourceLocation.parse(vertexShader), (address, dot) -> {});
    }

    /** Throws shaderc's report, under the key's name, when the stage does not compile. */
    private static String vertex(ShaderAssembly assembly, ProgramKey key) {
        String glsl = assembly.vertex(key);
        MemoryUtil.memFree(GlslCompiler.compile(key + ".vert", glsl, Shaderc.shaderc_glsl_vertex_shader,
                GlslCompiler.Settings.OPTIMIZED));
        return glsl;
    }

    private static String fragment(ShaderAssembly assembly, ProgramKey key) {
        String glsl = assembly.fragment(key);
        MemoryUtil.memFree(GlslCompiler.compile(key + ".frag", glsl, Shaderc.shaderc_glsl_fragment_shader,
                GlslCompiler.Settings.OPTIMIZED));
        return glsl;
    }

    /** The count decides which pack programs can draw a depth layer at a time. */
    @Test
    void flywheelsVaryingsAreAsManyAsThePlannerCounts() {
        assertEquals(ObjectMotionOutput.FLYWHEEL_VARYINGS, ShaderAssembly.COLORWHEEL_VARYINGS.size());
    }

    @Test
    void aProgramOfStandInShadersCompilesInEveryContext() {
        ShaderAssembly assembly = new ShaderAssembly(new ShaderSources(standIns()));
        InstanceType<?> kinds = type("test:instance/kinds.vert", Layouts.everyKind());
        for (Context context : Context.values()) {
            ProgramKey key = standIn(context);
            String vertex = vertex(assembly, key);
            assertEquals(context.embedded(), vertex.contains("#define FLW_EMBEDDED\n"));
            assertEquals(context.crumbling(), vertex.contains("#define _FLW_CRUMBLING\n"));
            assertTrue(vertex.indexOf("struct FlwInstance") < vertex.indexOf("// test:instance/dot.vert"));
            assertTrue(vertex.indexOf("// test:util/shift.glsl") < vertex.indexOf("// test:instance/dot.vert"));
            assertTrue(fragment(assembly, key).contains("#define _FLW_USE_DISCARD\n"));
            ProgramKey solid = new ProgramKey(kinds, key.materialVertex(), key.materialFragment(), key.fog(),
                    NO_CUTOUT, ResourceLocation.parse("test:light/scene.glsl"), context);
            vertex(assembly, solid);
            assertFalse(fragment(assembly, solid).contains("#define _FLW_USE_DISCARD"), "nothing to discard");
        }
    }

    /** ChainInstance's layout, element for element; a change there needs one here. */
    private static Layouts chainLayout() {
        return new Layouts().vector("light", FloatRepr.UNSIGNED_SHORT, 2)
                .vector("endLight", FloatRepr.UNSIGNED_SHORT, 2)
                .matrix("pose", FloatRepr.FLOAT, 4)
                .vector("middle", FloatRepr.FLOAT, 3)
                .scalar("span", FloatRepr.FLOAT)
                .scalar("scroll", FloatRepr.FLOAT);
    }

    @Test
    void theChainWriterFollowsItsLayout() {
        Layout layout = chainLayout().build();
        Map<String, Layout.Element> elements = layout.asMap();
        assertEquals(ChainInstance.LIGHT, elements.get("light").byteOffset());
        assertEquals(ChainInstance.END_LIGHT, elements.get("endLight").byteOffset());
        assertEquals(ChainInstance.POSE, elements.get("pose").byteOffset());
        assertEquals(ChainInstance.MIDDLE, elements.get("middle").byteOffset());
        assertEquals(ChainInstance.SPAN, elements.get("span").byteOffset());
        assertEquals(ChainInstance.SCROLL, elements.get("scroll").byteOffset());
        assertEquals(ChainInstance.BYTES, layout.byteSize());
    }

    @Test
    void theChainCompilesInEveryContextAndGivesPacksItsTextureCentre() {
        InstanceType<?> chain = type("chimera:instance/chain.vert", chainLayout());
        ShaderAssembly plain = new ShaderAssembly(new ShaderSources(standIns()));
        ShaderAssembly pack = new ShaderAssembly(new ShaderSources(InstancedStages.files()));
        for (Context context : Context.values()) {
            vertex(plain, on(chain, standIn(context)));
            String packed = pack.packVertex(on(chain, InstancedStages.standIn(context)), PACK_STAGE, 2);
            compiles("chain " + context, packed);
            assertTrue(packed.indexOf("#define _CHIMERA_INSTANCE_MID_TEXCOORD") < packed.indexOf(
                    "#ifdef _CHIMERA_INSTANCE_MID_TEXCOORD"), "defined before pack_main.vert asks");
        }
    }

    /** {@code key} with another kind of instance. */
    private static ProgramKey on(InstanceType<?> type, ProgramKey key) {
        return new ProgramKey(type, key.materialVertex(), key.materialFragment(), key.fog(), key.cutout(), key.light(),
                key.context());
    }

    @Test
    void flywheelsLightSettingAndDebugViewsCompile() {
        ProgramKey embedded = standIn(Context.EMBEDDED);
        for (String light : List.of("FLAT", "TRI_LINEAR", "SMOOTH", "SMOOTH_INNER_FACE_CORRECTED")) {
            FlywheelSettings settings = FlywheelSettings.of(light, 0);
            String vertex = vertex(new ShaderAssembly(new ShaderSources(standIns()), settings), embedded);
            assertTrue(vertex.contains("#define _FLW_LIGHT_SMOOTHNESS " + settings.lightSmoothness() + "\n"), light);
            assertEquals(light.endsWith("CORRECTED"), vertex.contains("#define _FLW_INNER_FACE_CORRECTION\n"));
        }
        for (int mode = 1; mode <= 7; mode++) {
            ShaderAssembly assembly = new ShaderAssembly(new ShaderSources(standIns()), FlywheelSettings.of("FLAT",
                    mode));
            assertTrue(vertex(assembly, embedded).contains("#define _CHIMERA_DEBUG_MODE " + mode + "\n"));
            fragment(assembly, embedded);
        }
        // a pack's fragment stage is its own, so its build gets the light setting and no debug view
        String pack = new ShaderAssembly(new ShaderSources(InstancedStages.files()), FlywheelSettings.of("FLAT", 2))
                .packVertex(InstancedStages.standIn(Context.EMBEDDED), PACK_STAGE, 2);
        compiles("pack", pack);
        assertTrue(pack.contains("#define _FLW_LIGHT_SMOOTHNESS 0\n"));
        assertFalse(pack.contains("_CHIMERA_DEBUG_MODE"));
    }

    private static ProgramKey standIn(Context context) {
        return new ProgramKey(type("test:instance/dot.vert", new Layouts()
                .vector("pos", FloatRepr.FLOAT, 3)
                .vector("color", FloatRepr.NORMALIZED_UNSIGNED_BYTE, 4)
                .vector("light", IntegerRepr.SHORT, 2)), ResourceLocation.parse("test:material/plain.vert"),
                ResourceLocation.parse("test:material/plain.frag"), ResourceLocation.parse("test:fog/none.glsl"),
                ResourceLocation.parse("test:cutout/half.glsl"), ResourceLocation.parse("test:light/level.glsl"),
                context);
    }

    /** Shaders a mod might ship, written to reach every part of the internals. */
    private static ModShaders standIns() {
        return new ModShaders()
                .put("test:instance/dot.vert", """
                        #include "test:util/shift.glsl"
                        void flw_instanceVertex(in FlwInstance i) {
                            flw_vertexPos.xyz = shift(flw_vertexPos.xyz, i.pos);
                            flw_vertexColor *= i.color;
                            flw_vertexLight = max(vec2(i.light) / 256.0, flw_vertexLight);
                        }
                        """)
                .put("test:util/shift.glsl",
                        "vec3 shift(vec3 from, vec3 by) { return from + by * flw_renderSeconds; }\n")
                .put("test:instance/kinds.vert", "void flw_instanceVertex(in FlwInstance i) { flw_vertexPos.x += "
                        + Layouts.EVERY_KIND_SUM + "; }\n")
                // a mod's shader may use a name Flywheel's internals define later in the stage
                .put("test:material/plain.vert", """
                        float diffuse(vec3 normal) { return normal.y; }
                        void flw_materialVertex() { flw_vertexColor.a = diffuse(flw_vertexNormal) + flw_vertexId; \
                        gl_VertexID; }
                        """)
                .put("test:material/plain.frag", "void flw_materialFragment() { flw_fragColor.a *= 0.5; }\n")
                .put("test:fog/none.glsl", "vec4 flw_fogFilter(vec4 color) { return color; }\n")
                .put("test:cutout/half.glsl", "bool flw_discardPredicate(vec4 color) { return color.a < 0.5; }\n")
                .put("flywheel:cutout/off.glsl", "bool flw_discardPredicate(vec4 color) { return false; }\n")
                .put("test:light/level.glsl", """
                        void flw_shaderLight() {
                            FlwLightAo light;
                            if (flw_light(flw_vertexPos.xyz, flw_vertexNormal, light)) flw_fragLight = light.light;
                        }
                        """)
                // what Sable's replacement light shaders ask of the internals
                .put("test:light/scene.glsl", """
                        void flw_shaderLight() {
                            #ifdef FLW_EMBEDDED
                            ivec3 origin = flw_renderOrigin;
                            if (flw_vertexLightingSceneId != 0) origin = ivec3(0);
                            FlwLightAo light;
                            if (flw_light(flw_vertexLightingSceneId, flw_vertexLightingPos.xyz, flw_vertexNormal, \
                        origin, light)) flw_fragLight = light.light;
                            vec2 fetched;
                            if (flw_lightFetch(flw_vertexLightingSceneId, ivec3(0), fetched)) flw_fragLight = fetched;
                            flw_fragLight.y *= flw_skyLightScale;
                            #endif
                        }
                        """);
    }

    /** The instance layouts of Flywheel 1.0.6 and Create 6.0.10, by the shader each is drawn with. */
    static List<InstanceType<?>> shippedTypes() {
        Layouts transformed = shared().matrix("pose", FloatRepr.FLOAT, 4);
        Layouts posed = shared().matrix("pose", FloatRepr.FLOAT, 4).matrix("normal", FloatRepr.FLOAT, 3);
        Layouts oriented = shared().vector("position", FloatRepr.FLOAT, 3).vector("pivot", FloatRepr.FLOAT, 3)
                .vector("rotation", FloatRepr.FLOAT, 4);
        Layouts shadow = new Layouts().vector("pos", FloatRepr.FLOAT, 3).vector("entityPosXZ", FloatRepr.FLOAT, 2)
                .vector("size", FloatRepr.FLOAT, 2).scalar("alpha", FloatRepr.FLOAT)
                .scalar("radius", FloatRepr.FLOAT);
        Layouts rotating = kinetic().vector("rotation", FloatRepr.FLOAT, 4).vector("pos", FloatRepr.FLOAT, 3)
                .scalar("speed", FloatRepr.FLOAT).scalar("offset", FloatRepr.FLOAT)
                .vector("axis", FloatRepr.NORMALIZED_BYTE, 3);
        Layouts scrolling = scroll(kinetic().vector("pos", FloatRepr.FLOAT, 3).vector("rotation", FloatRepr.FLOAT, 4));
        Layouts scrollingTransformed = scroll(new Layouts().matrix("pose", FloatRepr.FLOAT, 4)
                .vector("color", FloatRepr.NORMALIZED_UNSIGNED_BYTE, 4).vector("light", IntegerRepr.SHORT, 2)
                .vector("overlay", IntegerRepr.SHORT, 2));
        Layouts fluid = new Layouts().matrix("pose", FloatRepr.FLOAT, 4)
                .vector("color", FloatRepr.NORMALIZED_UNSIGNED_BYTE, 4).vector("light", IntegerRepr.SHORT, 2)
                .vector("overlay", IntegerRepr.SHORT, 2).scalar("progress", FloatRepr.FLOAT)
                .scalar("vScale", FloatRepr.FLOAT).scalar("v0", FloatRepr.FLOAT);
        return List.of(type("flywheel:instance/transformed.vert", transformed),
                type("flywheel:instance/posed.vert", posed), type("flywheel:instance/oriented.vert", oriented),
                type("flywheel:instance/shadow.vert", shadow), type("create:instance/rotating.vert", rotating),
                type("create:instance/scrolling.vert", scrolling),
                type("create:instance/scrolling_transformed.vert", scrollingTransformed),
                type("create:instance/fluid.vert", fluid));
    }

    private static Layouts shared() {
        return new Layouts().vector("color", FloatRepr.NORMALIZED_UNSIGNED_BYTE, 4)
                .vector("overlay", IntegerRepr.SHORT, 2).vector("light", FloatRepr.UNSIGNED_SHORT, 2);
    }

    private static Layouts kinetic() {
        return new Layouts().vector("color", FloatRepr.NORMALIZED_UNSIGNED_BYTE, 4)
                .vector("light", IntegerRepr.SHORT, 2).vector("overlay", IntegerRepr.SHORT, 2);
    }

    private static Layouts scroll(Layouts layout) {
        return layout.vector("speed", FloatRepr.FLOAT, 2).vector("diff", FloatRepr.FLOAT, 2)
                .vector("scale", FloatRepr.FLOAT, 2).vector("offset", FloatRepr.FLOAT, 2);
    }

    /** A pack's block-entity vertex stage, as Chimera converts one, with names Flywheel's code also uses. */
    private static final String PACK_STAGE = """
            #version 460
            invariant gl_Position;
            layout(binding = 0) uniform DynamicTransforms { mat4 ModelViewMat; };
            layout(binding = 1) uniform Projection { mat4 ProjMat; };
            """ + InstancedStages.ENTITY_INPUTS + """
            #define instance 2
            #define light vec3(1.0)
            #define flw_vertexPos nothing
            layout(location = 0) out vec4 tint;
            layout(location = 1) out vec2 uv;
            void chimeraWrapped_main() { tint = Color * light.x * float(instance); }
            #ifdef AN_OPTION_THAT_IS_OFF
            void main() { tint = vec4(0.0); }
            #else
            void main() {
                chimeraWrapped_main();
                uv = UV0 + MidTexCoord + vec2(UV1 + UV2) + vec2(EntityIds.xy) + ChimeraPackedTangent.xy + Normal.xy;
                gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
            }
            #endif
            """;

    private static void compiles(String name, String glsl) {
        MemoryUtil.memFree(GlslCompiler.compile(name, glsl, Shaderc.shaderc_glsl_vertex_shader,
                GlslCompiler.Settings.OPTIMIZED));
    }

    @Test
    void aPacksVertexStageDrawsInstances() {
        for (String label : List.of("stand-in", "stand-in on a structure", "stand-in being broken",
                "stand-in being broken on a structure")) {
            String glsl = InstancedStages.around(PACK_STAGE, 2).get(label);
            compiles(label, glsl);
            assertTrue(glsl.startsWith("#version 460\n"), "the pack's version line stays first");
            assertTrue(glsl.indexOf("_flw_unpackInstance") < glsl.indexOf("#define instance 2"),
                    "Flywheel's code comes before the pack's macros can reach it");
            assertFalse(glsl.contains(") in vec3 Position;"), "the pack's attributes are no longer inputs");
            assertTrue(glsl.contains("void chimeraPackMain() {\n"), "the pack's main runs from Flywheel's");
            assertEquals(1, glsl.split("void main\\(", -1).length - 1, "and only Flywheel's is left a main");
            assertTrue(glsl.contains("void chimeraWrapped_main() {"), "an earlier wrapped main keeps its name");
            int light = glsl.indexOf("// test:light/flat.glsl");
            assertTrue(light >= 0 && light < glsl.indexOf("flw_shaderLight();"),
                    "the material's light shader runs per vertex");
            assertTrue(glsl.contains("#define _CHIMERA_UNIFORMS 2\n") && glsl.contains("#define _CHIMERA_DRAW 3\n")
                    && glsl.contains("#define _CHIMERA_LIGHT_SECTIONS 7\n"), "buffers follow the pack's bindings");
            assertEquals(label.endsWith("structure"), glsl.contains("#define FLW_EMBEDDED\n"));
            assertEquals(label.contains("broken"), glsl.contains("#define _FLW_CRUMBLING\n"));
        }
    }

    @Test
    void aStageOnAnotherLayoutIsRefused() {
        String block = PACK_STAGE.replace("layout(location = 8) in vec4 ChimeraPackedTangent;\n", "");
        assertTrue(assertThrows(IllegalStateException.class, () -> InstancedStages.around(block, 2)).getMessage()
                .contains("8 of 9 inputs"));
        assertTrue(assertThrows(IllegalStateException.class,
                () -> InstancedStages.around(PACK_STAGE.replace("void main()", "void other()"), 2)).getMessage()
                .contains("no main"));
    }

    /**
     * Run with {@code -Pchimera.create.jar=<Create's jar>}, and {@code -Pchimera.sable.jar=<Sable's jar>} to lay
     * Sable's replacement light shaders over Flywheel's as the game would.
     */
    @Test
    void everyShippedShaderCompiles() throws IOException {
        String create = System.getProperty("chimera.create.jar", "");
        assumeTrue(!create.isBlank(), "needs -Pchimera.create.jar");
        ModShaders files = new ModShaders();
        try (InputStream jar = Files.newInputStream(Path.of(create))) {
            files.add(jar);
        }
        List<ResourceLocation> instanceShaders = new ArrayList<>(files.in("flywheel", "instance/"));
        instanceShaders.addAll(files.in("create", "instance/"));
        instanceShaders.removeIf(shader -> shader.getPath().contains("/cull/"));
        List<InstanceType<?>> types = shippedTypes();
        assertEquals(new TreeSet<>(instanceShaders), new TreeSet<>(types.stream().map(InstanceType::vertexShader)
                .toList()), "a layout for every instance shader the jars ship");
        compileEvery(files, types);
        cullEvery(files, types);
        Map<String, String> stages = InstancedStages.around(PACK_STAGE, 2);
        stages.forEach(ShaderAssemblyTest::compiles);
        assertEquals(types.size() + Context.values().length, stages.size(), "every shipped kind");

        String sable = System.getProperty("chimera.sable.jar", "");
        if (sable.isBlank()) return;
        try (InputStream jar = Files.newInputStream(Path.of(sable))) {
            files.add(jar);
        }
        assertTrue(files.read(EMBEDDED_LIGHT).contains("flw_vertexLightingSceneId"), "Sable's light shader");
        compileEvery(files, types);
    }

    /** The cull pass builds for every shipped type, with the bounding sphere shader each ships beside its own. */
    private static void cullEvery(ModShaders files, List<InstanceType<?>> types) {
        List<ResourceLocation> shipped = new ArrayList<>(files.in("flywheel", "instance/cull/"));
        shipped.addAll(files.in("create", "instance/cull/"));
        List<ResourceLocation> spheres = types.stream().map(type -> ResourceLocation.fromNamespaceAndPath(
                type.vertexShader().getNamespace(),
                type.vertexShader().getPath().replace("instance/", "instance/cull/").replace(".vert", ".glsl")))
                .toList();
        assertEquals(new TreeSet<>(shipped), new TreeSet<>(spheres), "a bounding sphere shader for every type");
        ShaderAssembly assembly = new ShaderAssembly(new ShaderSources(files));
        for (int index = 0; index < types.size(); index++) {
            cullCompiles(spheres.get(index).toString(), assembly.cull(types.get(index).layout(), spheres.get(index)));
        }
        cullCompiles("chain", assembly.cull(chainLayout().build(),
                ResourceLocation.fromNamespaceAndPath("chimera", "instance/cull/chain.glsl")));
    }

    private static void cullCompiles(String name, String glsl) {
        MemoryUtil.memFree(GlslCompiler.compile(name + " cull", glsl, Shaderc.shaderc_glsl_compute_shader,
                GlslCompiler.Settings.OPTIMIZED));
    }

    /** Each piece is tried against the default of every other, in every context. */
    private static void compileEvery(ModShaders files, List<InstanceType<?>> types) {
        ShaderAssembly assembly = new ShaderAssembly(new ShaderSources(files));
        InstanceType<?> first = types.get(0);
        for (Context context : Context.values()) {
            for (InstanceType<?> type : types) {
                for (ResourceLocation vertex : files.in("flywheel", "material/")) {
                    if (vertex.getPath().endsWith(".vert")) vertex(assembly, new ProgramKey(type, vertex,
                            DEFAULT_FRAGMENT, LINEAR_FOG, NO_CUTOUT, EMBEDDED_LIGHT, context));
                }
            }
            for (ResourceLocation fragment : files.in("flywheel", "material/")) {
                if (fragment.getPath().endsWith(".frag")) fragment(assembly, new ProgramKey(first, DEFAULT_VERTEX,
                        fragment, LINEAR_FOG, NO_CUTOUT, EMBEDDED_LIGHT, context));
            }
            for (ResourceLocation fog : files.in("flywheel", "fog/")) {
                fragment(assembly, new ProgramKey(first, DEFAULT_VERTEX, DEFAULT_FRAGMENT, fog, NO_CUTOUT,
                        EMBEDDED_LIGHT, context));
            }
            for (ResourceLocation cutout : files.in("flywheel", "cutout/")) {
                fragment(assembly, new ProgramKey(first, DEFAULT_VERTEX, DEFAULT_FRAGMENT, LINEAR_FOG, cutout,
                        EMBEDDED_LIGHT, context));
            }
            for (ResourceLocation light : files.in("flywheel", "light/")) {
                ProgramKey key = new ProgramKey(first, DEFAULT_VERTEX, DEFAULT_FRAGMENT, LINEAR_FOG, NO_CUTOUT,
                        light, context);
                fragment(assembly, key);
                // under a pack the light shader runs per vertex
                compiles(light + " per vertex", assembly.packVertex(key, PACK_STAGE, 2));
            }
        }
    }
}
