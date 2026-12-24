// SPDX-License-Identifier: LGPL-3.0-only
package net.chimera.flywheel;

import dev.engine_room.flywheel.api.instance.InstanceType;
import dev.engine_room.flywheel.api.layout.FloatRepr;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.chimera.flywheel.ProgramKey.Context;
import net.chimera.shaderpack.ObjectMotionOutput;
import net.minecraft.resources.ResourceLocation;

/** The vertex stages a shader pack's programs draw instances with, for tests that hold a pack's. */
public final class InstancedStages {
    public static final String EMBEDDED = "stand-in on a structure";
    static final String ENTITY_INPUTS = """
            layout(location = 0) in vec3 Position;
            layout(location = 1) in vec4 Color;
            layout(location = 2) in vec2 UV0;
            layout(location = 3) in ivec2 UV1;
            layout(location = 4) in ivec2 UV2;
            layout(location = 5) in vec3 Normal;
            layout(location = 6) in uvec4 EntityIds;
            layout(location = 7) in vec2 MidTexCoord;
            layout(location = 8) in vec4 ChimeraPackedTangent;
            """;

    private static final ResourceLocation STAND_IN_MATERIAL = ResourceLocation.parse("test:material/none.vert");
    private static final ResourceLocation SHIPPED_MATERIAL = ResourceLocation.parse("flywheel:material/default.vert");
    private static final ResourceLocation UNUSED = ResourceLocation.parse("test:unused.glsl");
    private static final ResourceLocation STAND_IN_LIGHT = ResourceLocation.parse("test:light/flat.glsl");
    private static final ResourceLocation SHIPPED_LIGHT =
            ResourceLocation.parse("flywheel:light/smooth_when_embedded.glsl");
    private static final ResourceLocation STAND_IN_FRAGMENT = ResourceLocation.parse("test:material/none.frag");
    private static final ResourceLocation STAND_IN_CUTOUT = ResourceLocation.parse("test:cutout/tenth.glsl");
    private static final ResourceLocation SHIPPED_FRAGMENT = ResourceLocation.parse("flywheel:material/default.frag");
    private static final ResourceLocation SHIPPED_CUTOUT = ResourceLocation.parse("flywheel:cutout/one_tenth.glsl");
    private static ModShaders files;
    private static List<InstanceType<?>> shipped;

    private InstancedStages() {}

    /** Shaders of a made-up kind of instance, and with {@code -Pchimera.create.jar} those Flywheel and Create ship. */
    static synchronized ModShaders files() {
        if (files != null) return files;
        ModShaders made = new ModShaders()
                .put("test:instance/offset.vert",
                        "void flw_instanceVertex(in FlwInstance i) { flw_vertexPos.xyz += i.offset; }\n")
                .put("test:material/none.vert", "void flw_materialVertex() {}\n")
                .put("test:material/none.frag", "void flw_materialFragment() {}\n")
                .put("test:cutout/tenth.glsl", "bool flw_discardPredicate(vec4 color) { return color.a < 0.1; }\n")
                // as Flywheel's flat light shader, which runs per vertex under a pack
                .put("test:light/flat.glsl", """
                        void flw_shaderLight() {
                            vec2 light;
                            if (flw_lightFetch(ivec3(floor(flw_vertexPos.xyz)) + flw_renderOrigin, light)) {
                                flw_fragLight = max(flw_fragLight, light);
                            }
                            flw_fragColor.rgb *= 1.0;
                        }
                        """);
        String create = System.getProperty("chimera.create.jar", "");
        if (!create.isBlank()) {
            try (InputStream jar = Files.newInputStream(Path.of(create))) {
                made.add(jar);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
            shipped = ShaderAssemblyTest.shippedTypes();
        } else {
            shipped = List.of();
        }
        files = made;
        return made;
    }

    /** A made-up kind of instance, whose shaders need no jar. */
    static ProgramKey standIn(Context context) {
        InstanceType<?> type = new Fixtures.ShapedType(new Layouts().vector("offset", FloatRepr.FLOAT, 3).build(),
                ResourceLocation.parse("test:instance/offset.vert"), (address, dot) -> {});
        return new ProgramKey(type, STAND_IN_MATERIAL, STAND_IN_FRAGMENT, UNUSED, STAND_IN_CUTOUT, STAND_IN_LIGHT,
                context);
    }

    private static ProgramKey shipped(InstanceType<?> type) {
        return new ProgramKey(type, SHIPPED_MATERIAL, SHIPPED_FRAGMENT, UNUSED, SHIPPED_CUTOUT, SHIPPED_LIGHT,
                Context.EMBEDDED);
    }

    /**
     * A Colorwheel program's stages rebuilt the same way, with the material's fragment shaders in front of its
     * fragment stage: the stand-in's in every context, the breaking overlay's included, again for a pack with
     * oldLighting, and with the Create jar Flywheel's own.
     *
     * @throws IllegalStateException when the vertex stage is not a converted terrain stage
     */
    public static Map<String, ObjectMotionOutput.Stages> aroundColorwheel(String boundVertex, String boundFragment,
                                                                        int firstBinding) {
        ShaderAssembly assembly = new ShaderAssembly(new ShaderSources(files()));
        Map<String, ObjectMotionOutput.Stages> stages = new LinkedHashMap<>();
        for (Context context : Context.values()) {
            stages.put(STAND_IN_LABELS.get(context), assembly.packColorwheel(standIn(context), boundVertex,
                    boundFragment, firstBinding, false));
        }
        stages.put("stand-in with oldLighting", assembly.packColorwheel(standIn(Context.LEVEL), boundVertex,
                boundFragment, firstBinding, true));
        for (InstanceType<?> type : shipped) {
            stages.put(type.vertexShader().toString(), assembly.packColorwheel(shipped(type), boundVertex,
                    boundFragment, firstBinding, false));
        }
        return stages;
    }

    /**
     * The stages for a see-through part's depth, around the same kinds of instance.
     *
     * @throws IllegalStateException when the vertex stage is not a converted terrain stage
     */
    public static Map<String, ObjectMotionOutput.Stages> layersOf(String boundVertex, int firstBinding) {
        ShaderAssembly assembly = new ShaderAssembly(new ShaderSources(files()));
        Map<String, ObjectMotionOutput.Stages> stages = new LinkedHashMap<>();
        for (Context context : List.of(Context.LEVEL, Context.EMBEDDED)) {
            stages.put("depth of " + STAND_IN_LABELS.get(context),
                    assembly.packLayer(standIn(context), boundVertex, firstBinding));
        }
        for (InstanceType<?> type : shipped) {
            stages.put("depth of " + type.vertexShader(), assembly.packLayer(shipped(type), boundVertex, firstBinding));
        }
        return stages;
    }

    /**
     * {@code boundVertex} rebuilt around each kind of instance, by label: the stand-in in every context and, with the
     * Create jar, every shipped kind on a moving structure.
     *
     * @throws IllegalStateException when the stage is not one instances can be drawn with
     */
    public static Map<String, String> around(String boundVertex, int firstBinding) {
        return around(boundVertex, firstBinding, ShaderAssembly::packVertex, Context.values());
    }

    /**
     * A converted terrain, water or shadow stage rebuilt the same way for block geometry, which is never broken.
     *
     * @throws IllegalStateException when the stage is not a converted terrain stage
     */
    public static Map<String, String> aroundTerrain(String boundVertex, int firstBinding) {
        return around(boundVertex, firstBinding, ShaderAssembly::packTerrainVertex, Context.LEVEL, Context.EMBEDDED);
    }

    private static Map<String, String> around(String boundVertex, int firstBinding, Assembler assembler,
                                              Context... contexts) {
        ShaderAssembly assembly = new ShaderAssembly(new ShaderSources(files()));
        Map<String, String> stages = new LinkedHashMap<>();
        for (Context context : contexts) {
            stages.put(STAND_IN_LABELS.get(context), assembler.assemble(assembly, standIn(context), boundVertex,
                    firstBinding));
        }
        for (InstanceType<?> type : shipped) {
            stages.put(type.vertexShader().toString(), assembler.assemble(assembly, shipped(type), boundVertex,
                    firstBinding));
        }
        return stages;
    }

    private static final Map<Context, String> STAND_IN_LABELS = Map.of(Context.LEVEL, "stand-in",
            Context.EMBEDDED, EMBEDDED, Context.CRUMBLING, "stand-in being broken",
            Context.EMBEDDED_CRUMBLING, "stand-in being broken on a structure");

    @FunctionalInterface
    private interface Assembler {
        String assemble(ShaderAssembly assembly, ProgramKey key, String boundVertex, int firstBinding);
    }
}
