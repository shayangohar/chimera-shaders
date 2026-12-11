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
import net.minecraft.resources.ResourceLocation;

/** The vertex stages a shader pack's block-entity program draws instances with, for tests that hold a pack's. */
public final class InstancedStages {
    private static final ResourceLocation STAND_IN_MATERIAL = ResourceLocation.parse("test:material/none.vert");
    private static final ResourceLocation SHIPPED_MATERIAL = ResourceLocation.parse("flywheel:material/default.vert");
    private static final ResourceLocation UNUSED = ResourceLocation.parse("test:unused.glsl");
    private static final ResourceLocation STAND_IN_LIGHT = ResourceLocation.parse("test:light/flat.glsl");
    private static final ResourceLocation SHIPPED_LIGHT =
            ResourceLocation.parse("flywheel:light/smooth_when_embedded.glsl");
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
        return new ProgramKey(type, STAND_IN_MATERIAL, UNUSED, UNUSED, UNUSED, STAND_IN_LIGHT, context);
    }

    /**
     * {@code boundVertex}, a pack program's vertex stage with {@code firstBinding} its first free descriptor
     * binding, rebuilt around each kind of instance, by a label. The kinds are a made-up one in the level,
     * on a moving structure and under the block-breaking overlay, and every shipped one on a moving structure
     * when the Create jar is given.
     *
     * @throws IllegalStateException when the stage is not one instances can be drawn with
     */
    public static Map<String, String> around(String boundVertex, int firstBinding) {
        ShaderAssembly assembly = new ShaderAssembly(new ShaderSources(files()));
        Map<String, String> stages = new LinkedHashMap<>();
        stages.put("stand-in", assembly.packVertex(standIn(Context.LEVEL), boundVertex, firstBinding));
        stages.put("stand-in on a structure",
                assembly.packVertex(standIn(Context.EMBEDDED), boundVertex, firstBinding));
        stages.put("stand-in being broken",
                assembly.packVertex(standIn(Context.CRUMBLING), boundVertex, firstBinding));
        for (InstanceType<?> type : shipped) {
            stages.put(type.vertexShader().toString(), assembly.packVertex(new ProgramKey(type, SHIPPED_MATERIAL,
                    UNUSED, UNUSED, UNUSED, SHIPPED_LIGHT, Context.EMBEDDED), boundVertex, firstBinding));
        }
        return stages;
    }
}
