// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import java.util.TreeSet;
import net.chimera.flywheel.Fixtures.ShapedType;
import net.chimera.flywheel.ProgramKey.Context;
import net.chimera.render.shader.GlslCompiler;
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

    /** Throws shaderc's report when a stage does not compile. */
    private static void compile(String name, String glsl, int kind) {
        MemoryUtil.memFree(GlslCompiler.compile(name, glsl, kind, GlslCompiler::optimize));
    }

    private static void compileBoth(ShaderAssembly assembly, ProgramKey key) {
        String name = key.instance().vertexShader() + " " + key.materialVertex() + " " + key.materialFragment() + " "
                + key.fog() + " " + key.cutout() + " " + key.light() + " " + key.context();
        compile(name + ".vert", assembly.vertex(key), Shaderc.shaderc_glsl_vertex_shader);
        compile(name + ".frag", assembly.fragment(key), Shaderc.shaderc_glsl_fragment_shader);
    }

    @Test
    void aProgramOfStandInShadersCompilesInEveryContext() {
        ModShaders files = new ModShaders()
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
                .put("test:material/plain.vert", "void flw_materialVertex() { flw_vertexId; gl_VertexID; }\n")
                .put("test:material/plain.frag", "void flw_materialFragment() { flw_fragColor.a *= 0.5; }\n")
                .put("test:fog/none.glsl", "vec4 flw_fogFilter(vec4 color) { return color; }\n")
                .put("test:cutout/half.glsl", "bool flw_discardPredicate(vec4 color) { return color.a < 0.5; }\n")
                .put("flywheel:cutout/off.glsl", "bool flw_discardPredicate(vec4 color) { return false; }\n")
                .put("test:light/level.glsl", """
                        void flw_shaderLight() {
                            FlwLightAo light;
                            if (flw_light(flw_vertexPos.xyz, flw_vertexNormal, light)) flw_fragLight = light.light;
                        }
                        """);
        ShaderAssembly assembly = new ShaderAssembly(new ShaderSources(files));
        InstanceType<?> dots = type("test:instance/dot.vert", new Layouts()
                .vector("pos", FloatRepr.FLOAT, 3)
                .vector("color", FloatRepr.NORMALIZED_UNSIGNED_BYTE, 4)
                .vector("light", IntegerRepr.SHORT, 2));
        for (Context context : Context.values()) {
            ProgramKey key = new ProgramKey(dots, ResourceLocation.parse("test:material/plain.vert"),
                    ResourceLocation.parse("test:material/plain.frag"), ResourceLocation.parse("test:fog/none.glsl"),
                    ResourceLocation.parse("test:cutout/half.glsl"), ResourceLocation.parse("test:light/level.glsl"),
                    context);
            compileBoth(assembly, key);
            String vertex = assembly.vertex(key);
            assertEquals(context == Context.EMBEDDED, vertex.contains("#define FLW_EMBEDDED\n"));
            assertEquals(context == Context.CRUMBLING, vertex.contains("#define _FLW_CRUMBLING\n"));
            assertTrue(vertex.indexOf("struct FlwInstance") < vertex.indexOf("// test:instance/dot.vert"));
            assertTrue(vertex.indexOf("// test:util/shift.glsl") < vertex.indexOf("// test:instance/dot.vert"));
            assertTrue(assembly.fragment(key).contains("#define _FLW_USE_DISCARD\n"));
            ProgramKey solid = new ProgramKey(dots, key.materialVertex(), key.materialFragment(), key.fog(),
                    NO_CUTOUT, key.light(), context);
            assertFalse(assembly.fragment(solid).contains("#define _FLW_USE_DISCARD"), "nothing to discard");
            compileBoth(assembly, solid);
        }
    }

    /** The instance layouts of Flywheel 1.0.6 and Create 6.0.10, by the shader each is drawn with. */
    private static List<InstanceType<?>> shippedTypes() {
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

        String sable = System.getProperty("chimera.sable.jar", "");
        if (sable.isBlank()) return;
        try (InputStream jar = Files.newInputStream(Path.of(sable))) {
            files.add(jar);
        }
        assertTrue(files.read(EMBEDDED_LIGHT).contains("flw_vertexLightingSceneId"), "Sable's light shader");
        compileEvery(files, types);
    }

    /** Each piece is tried against the default of every other, in every context. */
    private static void compileEvery(ModShaders files, List<InstanceType<?>> types) {
        ShaderAssembly assembly = new ShaderAssembly(new ShaderSources(files));
        InstanceType<?> first = types.get(0);
        for (Context context : Context.values()) {
            for (InstanceType<?> type : types) {
                for (ResourceLocation vertex : files.in("flywheel", "material/")) {
                    if (!vertex.getPath().endsWith(".vert")) continue;
                    compile(type.vertexShader() + " " + vertex + " " + context, assembly.vertex(new ProgramKey(type,
                            vertex, DEFAULT_FRAGMENT, LINEAR_FOG, NO_CUTOUT, EMBEDDED_LIGHT, context)),
                            Shaderc.shaderc_glsl_vertex_shader);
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
                fragment(assembly, new ProgramKey(first, DEFAULT_VERTEX, DEFAULT_FRAGMENT, LINEAR_FOG, NO_CUTOUT,
                        light, context));
            }
        }
    }

    private static void fragment(ShaderAssembly assembly, ProgramKey key) {
        compile(key.materialFragment() + " " + key.fog() + " " + key.cutout() + " " + key.light() + " "
                + key.context(), assembly.fragment(key), Shaderc.shaderc_glsl_fragment_shader);
    }
}
