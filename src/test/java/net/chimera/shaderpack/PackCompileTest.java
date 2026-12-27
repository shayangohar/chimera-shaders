// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.chimera.flywheel.InstancedStages;
import net.chimera.render.shader.ChimeraTerrainPipelines;
import net.chimera.render.shader.GlslCompiler;
import net.chimera.render.shader.HostPipelineLayout;
import net.chimera.render.shader.MrtPipelineContext;
import net.chimera.render.vertex.ChimeraVertexFormats;
import net.chimera.testing.TestPacks;
import org.junit.jupiter.api.Tag;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Compiles every program a pack plan would install, as the runtime prepares and compiles it, so a converter
 * defect shows up offline. Failing sources go to build/pack-report/.
 */
@Tag("packs")
final class PackCompileTest {
    /** The programs the Flywheel backend draws instances with: block entities', their casters' and the overlay's. */
    private static final Set<String> INSTANCED_LANES = Set.of("gbuffers_block", "gbuffers_block_translucent",
            "gbuffers_damagedblock", "gbuffers_entities", "gbuffers_entities_translucent", "shadow_block",
            "shadow_entities");
    /** The programs it draws block geometry with. */
    private static final Set<String> INSTANCED_TERRAIN_LANES = Set.of("gbuffers_terrain", "gbuffers_water", "shadow");
    private static final Set<String> BATCH_PROGRAMS = Set.of("gbuffers_terrain", "gbuffers_water");
    private static final Set<String> SHIP_PROGRAMS =
            Set.of("gbuffers_terrain", "gbuffers_water", "shadow", "shadow_cutout", "shadow_water");

    /** The programs it draws see-through parts with, a depth layer at a time. */
    private static final Set<String> SEE_THROUGH_LANES = Set.of("clrwl_gbuffers", "clrwl_gbuffers_translucent");
    // file extension and shaderc kind of each stage between the vertex and fragment stages
    private static final Map<String, String> BETWEEN_EXTENSIONS = Map.of("tess_control", ".tcs",
            "tess_evaluation", ".tes", "geometry", ".gsh");
    private static final Map<String, Integer> BETWEEN_KINDS = Map.of(
            "tess_control", Shaderc.shaderc_glsl_tess_control_shader,
            "tess_evaluation", Shaderc.shaderc_glsl_tess_evaluation_shader,
            "geometry", Shaderc.shaderc_glsl_geometry_shader);

    /**
     * Compile failures Iris would hit too, by pack and program: the name the error reports. The gate fails once one
     * compiles.
     */
    private static final Map<String, String> PACK_DEFECTS = Map.of(
            // it defines TRANSLUCENT, which leaves out the include that defines the function
            "RenderPearl v2.8.0-beta.4.zip clrwl_gbuffers_lightning", "unpack_un11_11_10");

    /** A program's stages rebuilt for each kind of instance, by label. */
    @FunctionalInterface
    private interface Around {
        Map<String, ObjectMotionOutput.Stages> apply(String boundVertex, String boundFragment, int firstBinding);
    }

    /** Rebuilds the vertex stage alone. */
    private static Around vertexOnly(BiFunction<String, Integer, Map<String, String>> around) {
        return (vertex, fragment, firstBinding) -> {
            Map<String, ObjectMotionOutput.Stages> stages = new LinkedHashMap<>();
            around.apply(vertex, firstBinding).forEach((kind, source) ->
                    stages.put(kind, new ObjectMotionOutput.Stages(source, fragment)));
            return stages;
        };
    }

    record Result(int compiled, List<String> failures, List<String> passComputes, List<String> packDefects) {
        Result(int compiled, List<String> failures) {
            this(compiled, failures, List.of(), List.of());
        }
    }

    static Result run(Path pack, PackProbe.Analysis analysis) {
        return run(pack, analysis, null);
    }

    /** As {@link #run(Path, PackProbe.Analysis)}, recording every compiled shader in {@code snapshot} when given. */
    static Result run(Path pack, PackProbe.Analysis analysis, ConvertedOutputSnapshot snapshot) {
        if (analysis.plan() == null) return new Result(0, List.of());
        try (PackSource.LoadResult loaded = PackSource.loadResult(pack)) {
            return run(pack, loaded.shadersDir(), analysis, snapshot);
        }
    }

    /** As {@link #run(Path, PackProbe.Analysis)}, reading computes from {@code shadersDir}, staged with options. */
    static Result run(Path pack, Path shadersDir, PackProbe.Analysis analysis) {
        return run(pack, shadersDir, analysis, null);
    }

    static Result run(Path pack, Path shadersDir, PackProbe.Analysis analysis, ConvertedOutputSnapshot snapshot) {
        if (analysis.plan() == null) return new Result(0, List.of());
        int compiled = 0;
        List<String> failures = new ArrayList<>();
        var compiler = new ProgramCompiler(pack, analysis.plan(), failures, snapshot, true);
        for (PackProgramPlan program : analysis.plan().activePrograms()) {
            // the runtime also admits by the report, so compiling alone cannot prove a program runs
            if (analysis.plan().shouldAttempt(program.name())
                    && !analysis.report().shouldAttempt(program.name())) {
                failures.add(program.name() + " report/plan admission disagreement: "
                        + analysis.report().program(program.name()).deviations());
            }
            if (compilable(analysis.plan(), program) && compiler.compiles(program)) compiled++;
        }
        // PackPlanBuilder.planningFailed and ProgramReportRules.reportRow catch one program's Chimera defect so
        // the pack still loads; count each one here as a failure so it stays visible
        for (ConformanceReport.ProgramReport row : analysis.report().programs()) {
            row.deviations().stream()
                    .filter(deviation -> deviation.startsWith(PackPlanBuilder.PLANNING_FAILED)
                            || deviation.startsWith(ProgramReportRules.REPORT_FAILED))
                    .forEach(deviation -> failures.add(row.name() + ": " + deviation));
        }
        // two textures under one resource key would load as one image (PackResourcePlan.keyConflicts)
        analysis.report().deviations().stream()
                .filter(deviation -> deviation.startsWith(PackResourcePlan.KEY_CONFLICT))
                .forEach(failures::add);
        List<String> passComputes = new ArrayList<>();
        compiled += compilePassComputes(pack, shadersDir, analysis.plan(), failures, passComputes, snapshot);
        List<String> defects = failures.stream().filter(failure -> packDefect(pack, failure)).toList();
        failures.removeAll(defects);
        return new Result(compiled, List.copyOf(failures), List.copyOf(passComputes), defects);
    }

    /** Whether {@code failure} is a listed defect of {@code pack}'s own source. */
    private static boolean packDefect(Path pack, String failure) {
        String prefix = pack.getFileName() + " ";
        return PACK_DEFECTS.entrySet().stream().anyMatch(defect -> defect.getKey().startsWith(prefix)
                && failure.startsWith(defect.getKey().substring(prefix.length()) + " ")
                && failure.contains("'" + defect.getValue() + "'"));
    }

    /**
     * Compiles the active programs {@code selected} names, without the pack-wide checks; returns the failures but
     * the pack's listed defects.
     */
    static List<String> compilePrograms(Path pack, PackProbe.Analysis analysis, Predicate<String> selected) {
        return compilePrograms(pack, analysis, selected, true);
    }

    /** The same, each program's other builds, such as for instances, only with {@code variants}. */
    static List<String> compilePrograms(Path pack, PackProbe.Analysis analysis, Predicate<String> selected,
                                        boolean variants) {
        List<String> failures = new ArrayList<>();
        var compiler = new ProgramCompiler(pack, analysis.plan(), failures, null, variants);
        for (PackProgramPlan program : analysis.plan().activePrograms()) {
            if (selected.test(program.name()) && compilable(analysis.plan(), program)) compiler.compiles(program);
        }
        failures.removeIf(failure -> packDefect(pack, failure));
        return failures;
    }

    private static boolean compilable(PackPlan plan, PackProgramPlan program) {
        return plan.shouldAttempt(program.name()) && program.convertedFragment() != null
                && program.interfacePlan() != null;
    }

    /** Translates and compiles every pass compute the plan runs, checking its value block; returns the count. */
    static int compilePassComputes(Path pack, Path shadersDir, PackPlan plan, List<String> failures,
                                   List<String> compiledNames, ConvertedOutputSnapshot snapshot) {
        int compiled = 0;
        try {
            for (var compute : PassComputePlan.build(plan, shadersDir).computes()) {
                if (!compute.supported()) continue;
                Map<String, Integer> written = new LinkedHashMap<>();
                for (var value : compute.values()) written.put(value.name(), value.offset());
                String error = compileComputeValues(compute.source(), PassComputePlan.VALUES_BLOCK, written,
                        snapshot, compute.name() + ".csh");
                if (compute.name().equals(System.getProperty("chimera.packCompile.dumpProgram"))) {
                    dump(pack, compute.name() + ".csh", compute.source());
                }
                if (error == null) {
                    compiled++;
                    compiledNames.add(compute.name());
                } else {
                    failures.add(compute.name() + ": " + error + " ["
                            + dump(pack, compute.name() + ".csh", compute.source()) + "]");
                }
            }
        } catch (RuntimeException failure) {
            failures.add("pass computes: " + failure);
        }
        return compiled;
    }

    /** Compiles programs as the runtime prepares them, with each input variant it builds, recording failures. */
    private static final class ProgramCompiler {
        private final Path pack;
        private final PackAdvancedResourcePlan resources;
        private final boolean separateAo;
        private final List<String> failures;
        private final ConvertedOutputSnapshot snapshot;
        private final boolean variants;

        ProgramCompiler(Path pack, PackPlan plan, List<String> failures, ConvertedOutputSnapshot snapshot,
                        boolean variants) {
            this.pack = pack;
            this.resources = plan.advancedResources();
            this.separateAo = plan.terrainShading().separateAo();
            this.failures = failures;
            this.snapshot = snapshot;
            this.variants = variants;
        }

        /** Compiles one prepared stage and records it under {@code key}; returns the error, or null. */
        private String check(String key, String source, boolean vertex) {
            return vertex ? check(key, source, Shaderc.shaderc_glsl_vertex_shader, "pack.vsh")
                    : check(key, source, Shaderc.shaderc_glsl_fragment_shader, "pack.fsh");
        }

        private String check(String key, String source, int kind, String file) {
            Outcome outcome = outcome(source, kind, file);
            if (snapshot != null) snapshot.record(key, source, outcome.spirvHash());
            return outcome.error();
        }

        /** Compiles the program's prepared stages and input variants; false when a stage or variant fails. */
        boolean compiles(PackProgramPlan program) {
            UniformRegistry.Stage stage = FamilyAdapterRegistry.stageFor(program.name());
            String vertex = PackPipelines.familyVertex(program);
            PackPipelines.PreparedPipeline prepared;
            try {
                prepared = PackPipelines.prepare(program, resources, stage, vertex);
                // the runtime checks these programs' whole descriptor set before creating them, and a
                // mismatch there stops the game
                if (stage == UniformRegistry.Stage.POST || FamilyAdapterRegistry.isShadowFamily(program.name())
                        || !prepared.between().present().isEmpty()) {
                    PackPipelines.prepareLayout(prepared, program.name(), resources);
                }
            } catch (RuntimeException failure) {
                failures.add(program.name() + " preparation: " + failure);
                return false;
            }
            String vertexError = check(program.name() + ".vsh", prepared.vertex(), true);
            String fragmentError = check(program.name() + ".fsh", prepared.fragment(), false);
            boolean betweenCompiles = prepared.between().present().stream()
                    .map(between -> checkBetween(program.name(), between)).toList().stream().allMatch(ok -> ok);
            boolean variantsCompile = LodProgram.isLod(program.name()) ? compileOnLods(program, prepared)
                    : !variants || compileInputVariants(program, stage)
                    & compileObjectMotion(program, stage, "object motion", prepared, movingLayout(program, stage))
                    & compileTerrainMotion(program, stage, prepared)
                    & compileDepthFirst(program, stage, "", prepared.vertex(), prepared.fragment());
            // -Pchimera.packCompile.dumpProgram=<name> writes that program's prepared stages for review
            if (program.name().equals(System.getProperty("chimera.packCompile.dumpProgram"))) {
                dump(pack, program.name() + ".vsh", prepared.vertex());
                prepared.between().present().forEach(between -> dump(pack,
                        program.name() + BETWEEN_EXTENSIONS.get(between.name()), between.source()));
                dump(pack, program.name() + ".fsh", prepared.fragment());
            }
            if (vertexError != null) failures.add(program.name() + " vertex: " + vertexError
                    + " [" + dump(pack, program.name() + ".vsh", prepared.vertex()) + "]");
            if (fragmentError != null) failures.add(program.name() + " fragment: " + fragmentError
                    + " [" + dump(pack, program.name() + ".fsh", prepared.fragment()) + "]");
            return vertexError == null && betweenCompiles && fragmentError == null && variantsCompile;
        }

        /** Compiles one stage the program runs between its vertex and fragment stages; false when it fails. */
        private boolean checkBetween(String program, BetweenStages.Stage between) {
            String extension = BETWEEN_EXTENSIONS.get(between.name());
            String error = check(program + extension, between.source(), BETWEEN_KINDS.get(between.name()),
                    "pack" + extension);
            if (error != null) failures.add(program + " " + between.name() + ": " + error
                    + " [" + dump(pack, program + extension, between.source()) + "]");
            return error == null;
        }

        /** Compiles the host-layout input variants the runtime builds for the family; false when one fails. */
        private boolean compileInputVariants(PackProgramPlan program, UniformRegistry.Stage stage) {
            String name = program.name();
            String vertex = program.convertedVertex();
            boolean ok = true;
            if (FamilyAdapterRegistry.isHandFamily(name)) {
                for (var host : ChimeraVertexFormats.handFormats().keySet()) {
                    ok &= compileLayoutVariant(program, stage, "hand input variant", host);
                }
            }
            if (name.equals("gbuffers_entities_translucent") || name.equals("gbuffers_block_translucent")) {
                // Iris's GLYPH text variant, for TEXT and TEXT_BE
                ok &= compileLayoutVariant(program, stage, "text input variant",
                        DefaultVertexFormat.POSITION_COLOR_TEX_LIGHTMAP);
            }
            if (name.equals("gbuffers_block") || name.equals("shadow_entities")) {
                // falling blocks and moving pistons on the block layout, Iris's MOVING_BLOCK
                ok &= compileLayoutVariant(program, stage, "moving-block input variant", DefaultVertexFormat.BLOCK);
            }
            ok &= compileInstancedVariants(program, stage);
            if (FamilyAdapterRegistry.isGlintFamily(name)) {
                // first-person glint: the same program under the hand projection
                ok &= compileVariant(program, stage, "hand glint variant", EntityVertexBridge.handGlintVertex(vertex));
            }
            if (FamilyAdapterRegistry.isSkyFamily(name)) {
                for (var contract : HostLayoutVertexBridge.SKY_CONTRACTS) {
                    ok &= compileVariant(program, stage, "sky input variant " + contract,
                            HostLayoutVertexBridge.skyVertexForContract(vertex, contract));
                }
            }
            return ok;
        }

        /** The builds the Flywheel backend draws instances with. */
        private boolean compileInstancedVariants(PackProgramPlan program, UniformRegistry.Stage stage) {
            String name = program.name();
            boolean ok = true;
            if (INSTANCED_LANES.contains(name)) {
                ok &= compileInstanced(program, stage, vertexOnly(InstancedStages::around));
            }
            if (INSTANCED_TERRAIN_LANES.contains(name)) {
                ok &= compileInstanced(program, stage, vertexOnly(InstancedStages::aroundTerrain));
            }
            if (SHIP_PROGRAMS.contains(name)) ok &= compileOnShips(program, stage);
            if (BATCH_PROGRAMS.contains(name)) ok &= compileBatches(program, stage);
            if (SEE_THROUGH_LANES.contains(name) && PackPipelines.takesDepthLayers(program)) {
                ok &= compileInstanced(program, stage, (bound, fragment, firstBinding) ->
                        InstancedStages.layersOf(bound, firstBinding));
            }
            // a Colorwheel program has Flywheel's fragment shaders in front of its own fragment stage too
            if (ColorwheelProgram.isColorwheel(name)) {
                ok &= compileInstanced(program, stage, (bound, fragment, firstBinding) ->
                        InstancedStages.aroundColorwheel(bound, PackPipelines.variantInput(fragment), firstBinding));
            }
            return ok;
        }

        /**
         * The program as the Flywheel backend draws instances with it: its stages behind Flywheel's, for each kind
         * of instance. The stages hold another mod's code, so they are compiled and not kept.
         */
        private boolean compileInstanced(PackProgramPlan program, UniformRegistry.Stage stage, Around around) {
            int before = failures.size();
            try {
                var prepared = PackPipelines.prepare(program, resources, stage, program.convertedVertex());
                var layout = PackPipelines.prepareLayout(prepared, program.name(), resources);
                int firstBinding = layout.descriptorBindings().size();
                boolean motion = PackPipelines.writesMoves(stage, program.familyAdapter().family())
                        && ObjectMotionOutput.refusal(program, MrtPipelineContext.LOGICAL_LIMIT) == null;
                around.apply(PackPipelines.variantInput(prepared.vertex()), prepared.fragment(), firstBinding)
                        .forEach((kind, stages) -> {
                            String source = stages.vertex();
                            if (separateAo && INSTANCED_TERRAIN_LANES.contains(program.name())) {
                                source = ChimeraTerrainPipelines.withSeparateAo(source);
                            }
                            String error = outcome(source, Shaderc.shaderc_glsl_vertex_shader, "pack.vsh").error();
                            if (error != null) failures.add(program.name() + " instanced " + kind + ": " + error);
                            if (!stages.fragment().equals(prepared.fragment())) {
                                String fs = outcome(stages.fragment(), Shaderc.shaderc_glsl_fragment_shader,
                                        "pack.fsh").error();
                                if (fs != null) {
                                    failures.add(program.name() + " instanced " + kind + " fragment: " + fs);
                                }
                            }
                            if (motion && kind.equals(InstancedStages.EMBEDDED)) {
                                var written = ObjectMotionOutput.addToInstances(source, stages.fragment(),
                                        layout.fields(UniformRegistry.DYNAMIC_TRANSFORMS_BINDING),
                                        program.geometryOutputPlan().objectMotionLocation());
                                String vs = outcome(written.vertex(), Shaderc.shaderc_glsl_vertex_shader,
                                        "pack.vsh").error();
                                String fs = outcome(written.fragment(), Shaderc.shaderc_glsl_fragment_shader,
                                        "pack.fsh").error();
                                if (vs != null) failures.add(program.name() + " instance motion vertex: " + vs);
                                if (fs != null) failures.add(program.name() + " instance motion fragment: " + fs);
                            }
                        });
            } catch (RuntimeException failure) {
                failures.add(program.name() + " instanced: " + failure);
            }
            return failures.size() == before;
        }

        /** The program as it draws Distant Horizons' LODs, its descriptors checked as its pipeline is built. */
        private boolean compileOnLods(PackProgramPlan program, PackPipelines.PreparedPipeline prepared) {
            String error;
            try {
                var layout = PackPipelines.prepareLayout(prepared, program.name(), resources);
                String vertex = LodPipelines.records(program).stages(PackPipelines.variantInput(prepared.vertex()),
                        prepared.fragment(), layout.descriptorBindings().size()).vertex();
                error = outcome(vertex, Shaderc.shaderc_glsl_vertex_shader, "pack.vsh").error();
                if (error != null) error += " [" + dump(pack, program.name() + "-lod.vsh", vertex) + "]";
            } catch (RuntimeException failure) {
                error = failure.toString();
            }
            if (error != null) failures.add(program.name() + " on LODs: " + error);
            return error == null;
        }

        /** The program as it draws the block batches mods write themselves. */
        private boolean compileBatches(PackProgramPlan program, UniformRegistry.Stage stage) {
            String error;
            try {
                var prepared = PackPipelines.prepare(program, resources, stage, program.convertedVertex());
                String vertex = BatchTerrainStage.of(PackPipelines.variantInput(prepared.vertex()));
                error = outcome(vertex, Shaderc.shaderc_glsl_vertex_shader, "pack.vsh").error();
            } catch (RuntimeException failure) {
                error = failure.toString();
            }
            if (error != null) failures.add(program.name() + " as a mod's batch: " + error);
            return error == null;
        }

        /** The program as it draws the blocks of Sable's ships. */
        private boolean compileOnShips(PackProgramPlan program, UniformRegistry.Stage stage) {
            int before = failures.size();
            try {
                var prepared = PackPipelines.prepare(program, resources, stage, program.convertedVertex());
                var layout = PackPipelines.prepareLayout(prepared, program.name(), resources);
                String vertex = ShipTerrainStage.of(PackPipelines.variantInput(prepared.vertex()),
                        layout.descriptorBindings().size());
                String error = outcome(vertex, Shaderc.shaderc_glsl_vertex_shader, "pack.vsh").error();
                if (error != null) failures.add(program.name() + " on ships: " + error);
                if (PackPipelines.writesMoves(stage, program.familyAdapter().family())
                        && ObjectMotionOutput.refusal(program, MrtPipelineContext.LOGICAL_LIMIT) == null) {
                    var written = ShipTerrainStage.withMotion(vertex, prepared.fragment(),
                            layout.fields(UniformRegistry.DYNAMIC_TRANSFORMS_BINDING),
                            program.geometryOutputPlan().objectMotionLocation());
                    String moving = outcome(written.vertex(), Shaderc.shaderc_glsl_vertex_shader, "pack.vsh").error();
                    if (moving != null) failures.add(program.name() + " motion on ships: " + moving);
                }
            } catch (RuntimeException failure) {
                failures.add(program.name() + " on ships: " + failure);
            }
            return failures.size() == before;
        }

        private boolean compileVariant(PackProgramPlan program, UniformRegistry.Stage stage, String label,
                                       String variant) {
            String error = check(variantKey(program, label, ".vsh"),
                    PackPipelines.prepare(program, resources, stage, variant).vertex(), true);
            if (error != null) failures.add(program.name() + " " + label + ": " + error);
            return error == null;
        }

        /** A native host layout's variant: its own inputs, and its own fragment where the layout has no overlay. */
        private boolean compileLayoutVariant(PackProgramPlan program, UniformRegistry.Stage stage, String label,
                                             VertexFormat host) {
            String fragment = EntityVertexBridge.fragmentForFormat(program.convertedFragment(), host);
            var prepared = PackPipelines.prepare(program, resources, stage,
                    EntityVertexBridge.layoutVertexForFormat(program.convertedVertex(), host), fragment);
            String layout = label + " " + String.join(",", host.getElementAttributeNames());
            String error = check(variantKey(program, layout, ".vsh"), prepared.vertex(), true);
            if (error != null) failures.add(program.name() + " " + label + ": " + error);
            String fragmentError = fragment.equals(program.convertedFragment())
                    ? null : check(variantKey(program, layout, ".fsh"), prepared.fragment(), false);
            if (fragmentError != null) failures.add(program.name() + " " + label + " fragment: " + fragmentError);
            boolean motion = compileObjectMotion(program, stage, layout + " object motion", prepared,
                    ChimeraVertexFormats.family(ChimeraVertexFormats.extendedLayout(host), true));
            return error == null && fragmentError == null && motion;
        }

        /** The layout a load for DLSS draws the program's main variant on; null where nothing moves. */
        private static VertexFormat movingLayout(PackProgramPlan program, UniformRegistry.Stage stage) {
            FamilyAdapterPlan.Family family = program.familyAdapter().family();
            if (!PackPipelines.writesMoves(stage, family)) return null;
            return switch (family) {
                case PARTICLE, PARTICLE_TRANSLUCENT -> ChimeraVertexFormats.MOVING_PARTICLE;
                default -> stage == UniformRegistry.Stage.ENTITY || stage == UniformRegistry.Stage.BLOCK
                        ? ChimeraVertexFormats.family(ChimeraVertexFormats.EXTENDED_ENTITY, true) : null;
            };
        }

        /**
         * The stages with DLSS's object motion output, as a load for DLSS builds a program that takes it on
         * {@code drawn}; false when they don't compile. The snapshot keys list the programs that take it.
         */
        private boolean compileObjectMotion(PackProgramPlan program, UniformRegistry.Stage stage, String label,
                                            PackPipelines.PreparedPipeline prepared, VertexFormat drawn) {
            if (drawn == null || !ObjectMotionOutput.applies(stage, drawn)
                    || ObjectMotionOutput.refusal(program, MrtPipelineContext.LOGICAL_LIMIT) != null) {
                return true;
            }
            return compileWritten(program, label, () -> ObjectMotionOutput.add(prepared.vertex(),
                    prepared.fragment(), drawn, program.geometryOutputPlan().objectMotionLocation()));
        }

        /** The stages of a terrain or water program a load for DLSS gives its copy at last frame's time. */
        private boolean compileTerrainMotion(PackProgramPlan program, UniformRegistry.Stage stage,
                                             PackPipelines.PreparedPipeline prepared) {
            if (!ObjectMotionOutput.appliesToTerrain(stage) || ObjectMotionOutput.terrainRefusal(program,
                    prepared.vertex(), MrtPipelineContext.LOGICAL_LIMIT) != null) {
                return true;
            }
            return compileWritten(program, "object motion", () -> ObjectMotionOutput.addToTerrain(prepared.vertex(),
                    prepared.fragment(), PackPipelines.prepareLayout(prepared, program.name(), resources)
                            .fields(UniformRegistry.DYNAMIC_TRANSFORMS_BINDING),
                    program.geometryOutputPlan().objectMotionLocation()));
        }

        /** Compiles the stages {@code writer} gives, recorded under {@code label}; false when they don't compile. */
        private boolean compileWritten(PackProgramPlan program, String label,
                                       Supplier<ObjectMotionOutput.Stages> writer) {
            ObjectMotionOutput.Stages written;
            try {
                written = writer.get();
            } catch (IllegalArgumentException failure) {
                failures.add(program.name() + " " + label + ": " + failure.getMessage());
                return false;
            }
            String vertexError = check(variantKey(program, label, ".vsh"), written.vertex(), true);
            String fragmentError = check(variantKey(program, label, ".fsh"), written.fragment(), false);
            if (vertexError != null) failures.add(program.name() + " " + label + " vertex: " + vertexError);
            if (fragmentError != null) failures.add(program.name() + " " + label + " fragment: " + fragmentError);
            return vertexError == null && fragmentError == null && compileDepthFirst(program,
                    FamilyAdapterRegistry.stageFor(program.name()), " " + label, written.vertex(), written.fragment());
        }

        /** A terrain program's depth without its colours. A pack may do what refuses it; a failed compile fails. */
        private boolean compileDepthFirst(PackProgramPlan program, UniformRegistry.Stage stage, String label,
                                          String vertex, String fragment) {
            if (stage != UniformRegistry.Stage.GEOMETRY) return true;
            GeometryOutputPlan outputs = program.geometryOutputPlan();
            String result;
            boolean compiles = true;
            try {
                String depth = TerrainDepthStage.of(vertex, fragment, program.betweenStages(),
                        outputs == null ? null : program.blendPlan().attachments(outputs.targetSlots()),
                        (source, kind) -> HostPipelineLayout.packModule(program.name(), source, kind));
                String error = outcome(depth, Shaderc.shaderc_glsl_fragment_shader, "pack.fsh").error();
                compiles = error == null;
                if (!compiles) failures.add(program.name() + label + " depth first: " + error);
                result = compiles ? "drawn" : "failed";
            } catch (TerrainDepthStage.Refusal refusal) {
                result = "refused, " + refusal.getMessage();
                // a pack's doing are the other reasons, but BSL gives none
                compiles = !refusal.getMessage().contains("doesn't parse")
                        && !pack.getFileName().toString().startsWith("BSL_");
                if (!compiles) failures.add(program.name() + label + " depth first: " + refusal.getMessage());
            } catch (HostPipelineLayout.ShaderCompilationFailure failure) {
                // the program's own stages, whose failure is recorded already
                return false;
            }
            System.out.printf("[chimera] depth first %s %s%s: %s%n", pack.getFileName(), program.name(), label, result);
            return compiles;
        }

        private static String variantKey(PackProgramPlan program, String label, String extension) {
            return program.name() + " [" + label + "]" + extension;
        }
    }

    /**
     * Compiles a compute source and checks its value block reads each value at the offset dispatch writes;
     * returns the first error or disagreement, or null. Under std140 a value after a vec3 takes its padding word.
     */
    static String compileComputeValues(String source, String block, Map<String, Integer> written) {
        return compileComputeValues(source, block, written, null, null);
    }

    private static String compileComputeValues(String source, String block, Map<String, Integer> written,
                                               ConvertedOutputSnapshot snapshot, String key) {
        Compiled compiled = spirv(source, Shaderc.shaderc_glsl_compute_shader, "pack.csh");
        if (snapshot != null) {
            snapshot.record(key, source, compiled.words() == null ? null : spirvHash(compiled.words()));
        }
        if (compiled.error() != null) return compiled.error();
        Map<String, Integer> read = blockMemberOffsets(compiled.words(), block);
        for (var value : written.entrySet()) {
            Integer offset = read.get(value.getKey());
            if (!value.getValue().equals(offset)) {
                return "uniform " + value.getKey() + " is written at offset " + value.getValue()
                        + " but the compiled block reads offset " + offset;
            }
        }
        return null;
    }

    /** Byte offset of each member of the named block, by member name, from SPIR-V decorations. */
    private static Map<String, Integer> blockMemberOffsets(int[] words, String block) {
        Map<Integer, String> names = new HashMap<>();
        Map<Long, String> memberNames = new HashMap<>();
        Map<Long, Integer> memberOffsets = new HashMap<>();
        for (int index = 5; index < words.length; ) {
            int count = words[index] >>> 16;
            int opcode = words[index] & 0xFFFF;
            if (count == 0) throw new IllegalStateException("malformed SPIR-V at word " + index);
            if (opcode == 5) { // OpName
                names.put(words[index + 1], spirvString(words, index + 2, index + count));
            } else if (opcode == 6) { // OpMemberName
                memberNames.put(member(words[index + 1], words[index + 2]),
                        spirvString(words, index + 3, index + count));
            } else if (opcode == 72 && words[index + 3] == 35) { // OpMemberDecorate ... Offset
                memberOffsets.put(member(words[index + 1], words[index + 2]), words[index + 4]);
            }
            index += count;
        }
        Map<String, Integer> offsets = new HashMap<>();
        for (var name : names.entrySet()) {
            if (!name.getValue().equals(block)) continue;
            for (var member : memberNames.entrySet()) {
                if ((int) (member.getKey() >>> 32) != name.getKey()) continue;
                offsets.put(member.getValue(), memberOffsets.get(member.getKey()));
            }
        }
        return offsets;
    }

    private static long member(int type, int member) {
        return ((long) type << 32) | (member & 0xFFFFFFFFL);
    }

    private static String spirvString(int[] words, int from, int end) {
        StringBuilder text = new StringBuilder();
        for (int index = from; index < end; index++) {
            for (int shift = 0; shift < 32; shift += 8) {
                int character = (words[index] >>> shift) & 0xFF;
                if (character == 0) return text.toString();
                text.append((char) character);
            }
        }
        return text.toString();
    }

    /** The compile error of {@code source} as the stage between vertex and fragment named {@code stage}, or null. */
    static String compileBetween(String source, String stage) {
        return outcome(source, BETWEEN_KINDS.get(stage), "pack" + BETWEEN_EXTENSIONS.get(stage)).error();
    }

    /** The first error line of {@code source} compiled as the runtime compiles a vertex or fragment, or null. */
    static String compile(String source, boolean vertex) {
        return vertex ? outcome(source, Shaderc.shaderc_glsl_vertex_shader, "pack.vsh").error()
                : outcome(source, Shaderc.shaderc_glsl_fragment_shader, "pack.fsh").error();
    }

    /** A shaderc result: the SPIR-V words on success, otherwise the first error line. */
    private record Compiled(int[] words, String error) {}

    /** A cached compile: the first error line or null, and the SPIR-V's short hash when it compiled. */
    private record Outcome(String error, String spirvHash) {}

    /**
     * Each distinct source compiles once per run. The device is part of the key, as a vendor extension
     * compiles as its equivalent only with the device's sized types.
     */
    private static final Map<String, Outcome> COMPILED = new ConcurrentHashMap<>();

    private static Outcome outcome(String source, int kind, String fileName) {
        String key = kind + ":" + PackDevice.current() + ":"
                + ConformanceReport.sha256(source.getBytes(StandardCharsets.UTF_8));
        return COMPILED.computeIfAbsent(key, ignored -> {
            Compiled compiled = spirv(source, kind, fileName);
            return new Outcome(compiled.error(), compiled.words() == null ? null : spirvHash(compiled.words()));
        });
    }

    /** The short hash of a SPIR-V module's words, as {@link ConvertedOutputSnapshot} records it. */
    private static String spirvHash(int[] words) {
        ByteBuffer bytes = ByteBuffer.allocate(words.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        bytes.asIntBuffer().put(words);
        return ConformanceReport.sha256(bytes.array()).substring(0, 16);
    }

    /**
     * Compiles each kind as the runtime does: a graphics stage takes the optimizer, whose validation rejects
     * what a plain compile passes, and a compute takes none, as in ComputeKernel.
     */
    private static Compiled spirv(String source, int kind, String fileName) {
        GlslCompiler.Settings settings = kind == Shaderc.shaderc_glsl_compute_shader ? GlslCompiler.Settings.PLAIN
                : GlslCompiler.Settings.OPTIMIZED;
        ByteBuffer bytes;
        try {
            bytes = GlslCompiler.compile(fileName, source, kind, settings);
        } catch (IllegalStateException failure) {
            String message = failure.getMessage().strip();
            // warnings precede errors in shaderc's report; name the first error
            return new Compiled(null, message.lines().filter(line -> line.contains("error")).findFirst()
                    .orElse(message.lines().findFirst().orElse("unknown")));
        }
        try {
            int[] words = new int[bytes.remaining() / 4];
            bytes.order(ByteOrder.nativeOrder()).asIntBuffer().get(words);
            return new Compiled(words, null);
        } finally {
            MemoryUtil.memFree(bytes);
        }
    }

    private static String dump(Path pack, String file, String source) {
        try {
            Path directory = Path.of("build", "pack-report",
                    pack.getFileName().toString().replaceAll("[^A-Za-z0-9._-]", "_"));
            Files.createDirectories(directory);
            Path target = directory.resolve(file);
            Files.writeString(target, source);
            return target.toString();
        } catch (IOException failure) {
            return "dump failed: " + failure.getMessage();
        }
    }

    /** Programs and pass computes of the selected dimension the plan will not run, sorted. */
    static SortedSet<String> rejectedPrograms(Path pack, PackProbe.Analysis analysis) {
        try (PackSource.LoadResult loaded = PackSource.loadResult(pack)) {
            return rejectedProgramsIn(loaded.shadersDir(), analysis);
        }
    }

    /** As {@link #rejectedPrograms}, reading pass computes from {@code shadersDir}, staged with options. */
    static SortedSet<String> rejectedProgramsIn(Path shadersDir, PackProbe.Analysis analysis) {
        SortedSet<String> rejected = new TreeSet<>();
        if (analysis.plan() == null) return rejected;
        for (PackProgramPlan program : analysis.plan().activePrograms()) {
            if (!analysis.plan().shouldAttempt(program.name())) rejected.add(program.name());
        }
        PassComputePlan.build(analysis.plan(), shadersDir).computes().stream()
                .filter(compute -> !compute.supported())
                .forEach(compute -> rejected.add(compute.name()));
        return rejected;
    }

    /** The rejections a load reports in chat (SkippedPrograms), each with its reason; the runtime adds its own. */
    static List<String> toldSkips(PackProbe.Analysis analysis, Collection<String> rejected) {
        return rejected.stream()
                .map(program -> analysis.report().program(program))
                .filter(row -> row != null && !SkippedPrograms.expected(row))
                .map(row -> row.name() + "=" + SkippedPrograms.reason(row.deviations()))
                .toList();
    }

    /** The report deviations that say why a program was rejected, for failure messages and OptionSweepTest. */
    static List<String> rejectionReasons(PackProbe.Analysis analysis, String program) {
        var report = analysis.report().program(program);
        if (report == null) return List.of();
        return report.deviations().stream().filter(deviation -> deviation.contains("UNSUPPORTED")
                || deviation.startsWith("PLAN_INELIGIBLE") || deviation.contains("FAILED")
                || deviation.contains("MALFORMED")).toList();
    }

    /**
     * Checks one pack for CorpusChecks: every installed program must compile, and the rejected set must match
     * the admission baseline, since compiling admitted programs alone cannot see a new rejection.
     *
     * {@code -Pchimera.packCompile.updateAdmission=true} records the rejected set in {@code recorded} instead.
     * Every compiled shader must also match its converted-output baseline; {@code -Pchimera.snapshot.update=true}
     * rewrites that, and {@code -Pchimera.snapshot.spirvOnly=true} compares SPIR-V alone.
     * {@code -Pchimera.device=amd} or {@code intel} compiles for that GPU against its own admission baseline,
     * with no converted-output check. Returns the rejected set.
     */
    static SortedSet<String> checkPack(Path pack, PackProbe.Analysis analysis, Map<String, TreeSet<String>> baseline,
                                       Map<String, TreeSet<String>> recorded, List<String> failures) {
        String key = pack.getFileName().toString();
        boolean defaultProfile = PackDevice.current().profile().equals(PackDevice.DEFAULT_PROFILE);
        ConvertedOutputSnapshot snapshot = defaultProfile ? new ConvertedOutputSnapshot(key) : null;
        Result result = run(pack, analysis, snapshot);
        if (snapshot != null) {
            failures.addAll(snapshot.compareWithBaseline(Boolean.getBoolean("chimera.snapshot.update"),
                    Boolean.getBoolean("chimera.snapshot.spirvOnly")));
        }
        SortedSet<String> rejected = rejectedPrograms(pack, analysis);
        System.out.printf("[chimera] pack compile %s: %d programs compile, %d failures, %d rejected,"
                + " pass computes %s%n", key, result.compiled(), result.failures().size(), rejected.size(),
                result.passComputes());
        System.out.printf("[chimera] pack skips told %s: %s%n", key, toldSkips(analysis, rejected));
        if (result.compiled() == 0) failures.add(key + ": no program compiled");
        result.failures().forEach(failure -> failures.add(key + " " + failure));
        if (Boolean.getBoolean("chimera.packCompile.updateAdmission")) {
            recorded.put(key, new TreeSet<>(rejected));
        } else {
            failures.addAll(admissionChanges(key, rejected, baseline.get(key), analysis));
        }
        PACK_DEFECTS.keySet().stream()
                .filter(defect -> defect.startsWith(key + " ") && result.packDefects().stream().noneMatch(
                        failure -> failure.startsWith(defect.substring(key.length() + 1) + " ")))
                .forEach(defect -> failures.add(defect + " no longer fails; drop it from PACK_DEFECTS"));
        return rejected;
    }

    /** The admission baseline of the current device profile: each pack's rejected programs. */
    static Path baselinePath() {
        String profile = PackDevice.current().profile();
        return TestPacks.baseline(profile.equals(PackDevice.DEFAULT_PROFILE)
                ? "pack_admission" : "pack_admission-" + profile);
    }

    private static List<String> admissionChanges(String key, Set<String> rejected, Set<String> expected,
                                                 PackProbe.Analysis analysis) {
        List<String> failures = new ArrayList<>();
        if (expected == null) {
            failures.add(key + ": no admission baseline; rejected=" + rejected
                    + " (run with -Pchimera.packCompile.updateAdmission=true after reviewing)");
            return failures;
        }
        for (String program : rejected) {
            if (!expected.contains(program)) {
                failures.add(key + " " + program + " newly rejected: " + rejectionReasons(analysis, program));
            }
        }
        for (String program : expected) {
            if (!rejected.contains(program)) {
                failures.add(key + " " + program
                        + " is now admitted; record it with -Pchimera.packCompile.updateAdmission=true");
            }
        }
        return failures;
    }

    private static final Type BASELINE_TYPE = new TypeToken<TreeMap<String, TreeSet<String>>>() {}.getType();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    static TreeMap<String, TreeSet<String>> readBaseline(Path path) throws IOException {
        return Files.isRegularFile(path) ? GSON.fromJson(Files.readString(path), BASELINE_TYPE) : new TreeMap<>();
    }

    static void writeBaseline(Path path, Map<String, TreeSet<String>> recorded) throws IOException {
        writeBaseline(path, recorded, true);
    }

    /**
     * Merges one shard's packs into the baseline, those with nothing rejected only with {@code empty}; the shards
     * write one at a time, under a file lock.
     */
    static void writeBaseline(Path path, Map<String, TreeSet<String>> recorded, boolean empty) throws IOException {
        // the lock file stays in build/; a shard waiting on the lock holds it open, so it is never deleted
        Path lock = Files.createDirectories(Path.of("build")).resolve(path.getFileName() + ".lock");
        try (FileChannel channel = FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            FileLock held = channel.lock();
            try {
                TreeMap<String, TreeSet<String>> baseline = readBaseline(path);
                baseline.putAll(recorded);
                if (!empty) baseline.values().removeIf(TreeSet::isEmpty);
                Files.writeString(path, GSON.toJson(baseline) + System.lineSeparator());
            } finally {
                held.release();
            }
        }
        System.out.println("[chimera] pack admission baseline written: " + path);
    }
}
