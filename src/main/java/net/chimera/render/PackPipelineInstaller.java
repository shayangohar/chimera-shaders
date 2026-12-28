// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.chimera.render.shader.ChimeraEntityBridge;
import net.chimera.render.shader.ChimeraTerrainPipelines;
import net.chimera.render.shader.HostLayoutLane;
import net.chimera.render.vertex.ChimeraVertexFormats;
import net.chimera.sable.SableMod;
import net.chimera.shaderpack.ColorwheelProgram;
import net.chimera.shaderpack.ConformanceReport;
import net.chimera.shaderpack.FamilyAdapterPlan;
import net.chimera.shaderpack.FamilyAdapterRegistry;
import net.chimera.shaderpack.LodPipelines;
import net.chimera.shaderpack.LodPlan;
import net.chimera.shaderpack.LodProgram;
import net.chimera.shaderpack.PackAdvancedResourcePlan;
import net.chimera.shaderpack.PackPipelines;
import net.chimera.shaderpack.PackPlan;
import net.chimera.shaderpack.PackProgram;
import net.chimera.shaderpack.PackProgramPlan;
import net.chimera.shaderpack.PackResourcePlan;
import net.chimera.shaderpack.PassComputePlan;
import net.chimera.shaderpack.SkippedPrograms;
import net.chimera.shaderpack.PostTargetPlan;
import net.chimera.shaderpack.ProgramImageBindingManifest;
import net.chimera.shaderpack.TargetSpec;
import net.chimera.shaderpack.TerrainMaterialPlan;
import net.chimera.shaderpack.UniformRegistry;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/** Builds one pack session's pipelines into the pass's pipeline set, recording each outcome in the report. */
final class PackPipelineInstaller {
    /** For ships, which Sable draws until their programs are built. */
    private static final LoadWait NO_WAIT = new LoadWait(() -> false);
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    /** Under {@code -Dchimera.traceTransitions}, also logs each installed program's converted source. */
    private static final boolean TRACE_TRANSITIONS = ChimeraRenderer.debugFlag("chimera.traceTransitions");
    private final ChimeraMainPass pass;

    private final PackPipelineSet pipelines;
    private final List<PackProgram> programs;
    // each null when the session has none
    private final PackPlan plan;
    private final ConformanceReport report;
    private final PackStorageBufferOwner storage;
    private final PackAdvancedImageOwner advancedImages;
    private final PackResourceOwner resources;

    PackPipelineInstaller(ChimeraMainPass pass) {
        this.pass = pass;
        this.pipelines = pass.pipelines;
        this.programs = pass.packPrograms;
        this.plan = pass.packPlan;
        this.report = pass.conformanceReport;
        this.storage = pass.packStorageBufferOwner;
        this.advancedImages = pass.packAdvancedImageOwner;
        this.resources = pass.packResourceOwner;
    }

    /** Builds every program the plan admits, those that bind pack images first, then by name. */
    void installPrograms() {
        pass.lods().load(plan);
        List<PackProgram> pipelinePrograms = new ArrayList<>(programs);
        if (plan != null) {
            pipelinePrograms.sort(Comparator
                    .comparing((PackProgram value) ->
                            plan.advancedResources().graphicsImages(value.name()).isEmpty())
                    .thenComparing(PackProgram::name));
        }
        for (PackProgram program : pipelinePrograms) {
            String name = program.name();
            PackProgramPlan programPlan = plan == null ? null : plan.program(name);
            if (authoredCloudDrawsNothing(name)) {
                pipelines.cloudsDrawNothing = true;
                markFamilyPipelineInstalled(name, PackProgramPlan.CLOUD_AUTHORED_NO_OUTPUT);
                continue;
            }
            String refusal = runtimeRefusal(name, programPlan);
            if (refusal != null) {
                markFamilyPipelineFallback(name, refusal);
                continue;
            }
            installProgram(name, programPlan);
        }
        lendColorwheelLanes(pipelines.laneVariants);
        LaneVariants seeThrough = pipelines.laneVariants.get(ChimeraEntityBridge.Family.COLORWHEEL_TRANSLUCENT);
        if (seeThrough != null) {
            LOGGER.debug("[chimera] pack see-through instances: {} order", seeThrough.layers() ? "depth" : "listed");
        }
    }

    /** Why a planned program may not install this session, or null when it may. */
    String runtimeRefusal(String name, PackProgramPlan programPlan) {
        boolean reportAllowed = report == null || report.shouldAttempt(name);
        boolean planAllowed = plan == null || plan.shouldAttempt(name);
        if (!reportAllowed || !planAllowed) {
            return declinedReason(name, programPlan);
        }
        PackAdvancedResourcePlan advanced = advancedResources();
        if (!advancedImagesAllowed(name, advanced)) {
            return "ADVANCED_RESOURCE_BRIDGE_UNAVAILABLE";
        }
        String unstorable = unstorableTargetImage(name, advanced);
        if (unstorable != null) return "TARGET_IMAGE_FORMAT_UNSUPPORTED:" + unstorable;
        boolean storageAllowed = plan == null
                || !advanced.bufferDependentPrograms().contains(name)
                || (storage != null && storage.programAvailable(name));
        if (!storageAllowed) {
            return storage == null
                    ? "STORAGE_BUFFER_OWNER_UNAVAILABLE" : storage.failureReason(name);
        }
        if (resources != null && !resources.programAvailable(name)) {
            return resources.failureDeviationForProgram(name);
        }
        return null;
    }

    /** The first colorimgN the program stores to that this device cannot make a storage image of, or null. */
    private String unstorableTargetImage(String name, PackAdvancedResourcePlan advanced) {
        for (PackAdvancedResourcePlan.GraphicsImageBinding binding : advanced.graphicsImages(name)) {
            if (binding.target() < 0) continue;
            TargetSpec target = pass.packTargetGraph == null ? null : pass.packTargetGraph.target(binding.target());
            if (target == null || !PackPassComputes.storageSupported(target.format())
                    || !PackPassComputes.storageSupported(binding.viewVkFormat())) {
                return binding.symbol();
            }
        }
        return null;
    }

    /** Why the report or the plan declines to attempt a program. */
    private String declinedReason(String name, PackProgramPlan programPlan) {
        if (plan != null && plan.isProgramDisabled(name)) {
            return "PROGRAM_DISABLED:" + name;
        }
        if (plan != null && plan.isProgramAlias(name)) {
            return "PROGRAM_ALIAS_RUNTIME_FALLBACK:" + name;
        }
        if (plan != null && !plan.resources().programAllowed(name)) {
            return plan.resources().unavailableReason(name);
        }
        return programPlan != null && !programPlan.executable() ? "PLAN_INELIGIBLE:" + name
                : "CONTRACT_UNSUPPORTED";
    }

    /** True unless the program uses pack images the session cannot serve. */
    private boolean advancedImagesAllowed(String name, PackAdvancedResourcePlan advanced) {
        return plan == null
                || !advanced.dependentPrograms().contains(name)
                || (advancedImages != null && advanced.imagesServable(name)
                && advancedImages.programImagesAvailable(name));
    }

    PackAdvancedResourcePlan advancedResources() {
        return plan == null ? PackAdvancedResourcePlan.empty() : plan.advancedResources();
    }

    TerrainMaterialPlan terrainMaterial() {
        return plan == null ? TerrainMaterialPlan.legacy() : plan.terrainMaterial();
    }

    /** Installs one admitted program's pipelines through its family's installer. */
    void installProgram(String name, PackProgramPlan programPlan) {
        if (ColorwheelProgram.isColorwheel(name)) {
            installColorwheel(name, programPlan);
        } else if (LodProgram.isLod(name)) {
            installLod(name, programPlan);
        } else if (FamilyAdapterRegistry.isShadowTerrain(name)) {
            installShadow(name, programPlan);
        } else if (FamilyAdapterRegistry.isShadowEntityFamily(name)) {
            installShadowEntities(name, programPlan);
        } else if (PostTargetPlan.isFullscreenProgramName(name)) {
            installPost(name, programPlan);
        } else if (name.equals("gbuffers_terrain")) {
            installTerrain(name, programPlan);
        } else if (name.equals("gbuffers_water")) {
            installWater(name, programPlan);
        } else if (name.equals("gbuffers_skybasic") || name.equals("gbuffers_skytextured")) {
            installSky(name, programPlan);
        } else if (name.equals("gbuffers_clouds")) {
            installCloud(name, programPlan);
        } else {
            installFamilyProgram(name, programPlan);
        }
    }

    /** A dh_* program, which only Distant Horizons' records are drawn with. The pack starts while it compiles. */
    private void installLod(String name, PackProgramPlan programPlan) {
        LodProgram program = LodProgram.forName(name);
        if (!(program.shadow() ? plan.lods().shadows() : plan.lods().drawn())) {
            markFamilyPipelineFallback(name, program.shadow() ? LodPlan.NO_SHADOWS : LodPlan.MISSING);
            return;
        }
        PackAdvancedResourcePlan advanced = advancedResources();
        LaneVariants variants = attachedVariants(name, false, program.shadow()
                ? variant -> PackPipelines.compileShadowVariant(programPlan, variant, advanced, storage)
                : terrainCompiler(programPlan), NO_WAIT);
        pipelines.lods.put(program, variants);
        variants.start(program, LodPipelines.records(programPlan));
        if (report != null) {
            report.markRuntime(name, ConformanceReport.RuntimeDisposition.INSTALLED, "LOD_COMPILES_MEANWHILE:" + name);
        }
    }

    /** A Colorwheel program, which only the Flywheel backend draws. */
    private void installColorwheel(String name, PackProgramPlan programPlan) {
        ColorwheelProgram program = ColorwheelProgram.forName(name);
        PackAdvancedResourcePlan advanced = advancedResources();
        boolean layers = !program.shadow() && plan.instancesInDepthOrder()
                && PackPipelines.takesDepthLayers(programPlan);
        pipelines.laneVariants.put(ChimeraEntityBridge.Family.of(program), attachedVariants(name, layers, variant ->
                program.shadow() ? PackPipelines.compileShadowVariant(programPlan, variant, advanced, storage)
                        : PackPipelines.compileTerrainVariant(programPlan, variant, advanced, storage)));
        if (report != null) {
            report.markRuntime(name, ConformanceReport.RuntimeDisposition.INSTALLED,
                    "COLORWHEEL_BUILT_AT_FIRST_DRAW:" + name);
        }
    }

    /** A Colorwheel program the pack lacks draws with its base, as in Colorwheel: the base's lane serves both. */
    static void lendColorwheelLanes(Map<ChimeraEntityBridge.Family, LaneVariants> lanes) {
        for (ColorwheelProgram program : ColorwheelProgram.values()) {
            ChimeraEntityBridge.Family lane = ChimeraEntityBridge.Family.of(program);
            LaneVariants base = program.base() == null ? null
                    : lanes.get(ChimeraEntityBridge.Family.of(program.base()));
            if (base != null) lanes.putIfAbsent(lane, base);
        }
    }

    /** Installs any other gbuffers program; an exact name takes its own installer before its family's. */
    void installFamilyProgram(String name, PackProgramPlan programPlan) {
        if (name.equals("gbuffers_entities")) {
            installEntities(name, programPlan);
        } else if (FamilyAdapterRegistry.isWorldEntityFamily(name)) {
            installWorldEntity(name, programPlan);
        } else if (name.equals("gbuffers_block")) {
            installBlock(name, programPlan);
        } else if (name.equals("gbuffers_block_translucent")) {
            installBlockTranslucent(name, programPlan);
        } else if (FamilyAdapterRegistry.isBlockFamily(name)) {
            installDamagedBlock(name, programPlan);
        } else if (name.equals("gbuffers_hand") || FamilyAdapterRegistry.isHandFamily(name)) {
            installHand(name, programPlan);
        } else if (name.equals("gbuffers_particles")) {
            installParticles(name, programPlan);
        } else if (FamilyAdapterRegistry.isParticleLike(name)) {
            installTranslucentParticles(name, programPlan);
        } else if (name.equals("gbuffers_beaconbeam")) {
            installBeaconBeam(name, programPlan);
        } else if (!HostLayoutLane.forProgram(name).isEmpty()) {
            installHostLayoutLanes(name, programPlan);
        } else {
            markFamilyPipelineFallback(name, "CONTRACT_UNSUPPORTED");
        }
    }

    /** A shadow terrain program, on the pack-wide terrain format. */
    void installShadow(String name, PackProgramPlan programPlan) {
        PackPipelines.PackShadow shadow = PackPipelines.buildShadow(programPlan,
                terrainMaterial(),
                advancedResources(), storage);
        if (shadow == null) {
            if (report != null) {
                report.markRuntime(name,
                        ConformanceReport.RuntimeDisposition.IDENTITY_FALLBACK,
                        "PIPELINE_BUILD_FAILED");
            }
            logBuildFallback(name, "build failed");
            return;
        }
        if (!attachPackStoragePipeline(name, shadow.pipeline(), shadow.imageBindings())) {
            shadow.pipeline().cleanUp();
            return;
        }
        PackAdvancedResourcePlan advanced = advancedResources();
        LaneVariants.Compiler compiler =
                variant -> PackPipelines.compileShadowVariant(programPlan, variant, advanced, storage);
        if (name.equals("shadow_water")) {
            pipelines.shadowWaterPipeline = shadow.pipeline();
        } else if (name.equals("shadow_cutout")) {
            pipelines.shadowCutoutPipeline = shadow.pipeline();
        } else {
            pipelines.shadowPipeline = shadow.pipeline();
            pipelines.laneVariants.put(ChimeraEntityBridge.Family.SHADOW_TERRAIN,
                    attachedVariants(name, false, compiler));
        }
        if (SableMod.supported()) pipelines.putShipShadow(name, attachedVariants(name, false, compiler, NO_WAIT));
        if (report != null) {
            report.markRuntime(name,
                    ConformanceReport.RuntimeDisposition.INSTALLED, null);
        }
        if (storage != null) {
            storage.markPipelineInstalled(name);
        }
        LOGGER.debug("[chimera] pack {}: ok (samplers={})", name, Arrays.toString(shadow.samplerSlots()));
        if (TRACE_TRANSITIONS) {
            LOGGER.info("[chimera] pack shadow converted fragment:\n{}", shadow.convertedFragment());
        }
    }

    /** shadow_entities, with a block-layout variant for moving blocks, or shadow_block (Iris SHADOW_BLOCK). */
    void installShadowEntities(String name, PackProgramPlan programPlan) {
        PackPipelines.PackEntity casters = PackPipelines.buildShadowEntities(programPlan,
                advancedResources(), storage);
        if (casters == null) {
            markFamilyPipelineFallback(name, "SHADOW_ENTITY_PIPELINE_BUILD_FAILED");
            return;
        }
        if (!attachPackStoragePipeline(name, casters.pipeline(), casters.imageBindings())) {
            casters.pipeline().cleanUp();
            return;
        }
        LaneVariants variants = laneVariants(name, programPlan, UniformRegistry.Stage.SHADOW_ENTITY);
        if (name.equals("shadow_block")) {
            pipelines.shadowBlock = casters;
            pipelines.laneVariants.put(ChimeraEntityBridge.Family.SHADOW_BLOCK, variants);
        } else {
            pipelines.laneVariants.put(ChimeraEntityBridge.Family.SHADOW_ENTITIES, variants);
            pipelines.shadowEntities = casters;
            pipelines.shadowMovingBlock = buildLayoutVariant(name, programPlan, DefaultVertexFormat.BLOCK,
                    "moving_block");
        }
        markFamilyPipelineInstalled(name, "SHADOW_ENTITY_PIPELINE_INSTALLED");
    }

    /** A fullscreen program: a post stage, or a shadowcomp pass over the shadowcolor targets. */
    void installPost(String name, PackProgramPlan programPlan) {
        PackPipelines.PackPost post = PackPipelines.buildPost(programPlan,
                plan == null ? PackResourcePlan.empty() : plan.resources(), advancedResources(), storage);
        if (post == null) {
            if (report != null) {
                report.markRuntime(name,
                        ConformanceReport.RuntimeDisposition.IDENTITY_FALLBACK,
                        "PIPELINE_BUILD_FAILED");
            }
            logBuildFallback(name, "build failed");
            return;
        }
        if (!attachPackStoragePipeline(name, post.pipeline(), post.imageBindings())) {
            post.pipeline().cleanUp();
            return;
        }
        (PassComputePlan.isShadowcomp(name) ? pipelines.shadowcompStages : pipelines.postStages).add(post);
        if (name.equals("final")) {
            pipelines.finalPost = post;
        }
        if (report != null) {
            report.markRuntime(name,
                    ConformanceReport.RuntimeDisposition.INSTALLED, null);
        }
        if (storage != null) {
            storage.markPipelineInstalled(name);
        }
        LOGGER.debug("[chimera] pack {}: ok (samplers={})", name, Arrays.toString(post.samplerSlots()));
        if (TRACE_TRANSITIONS) {
            LOGGER.info("[chimera] pack {} converted fragment:\n{}", name, post.convertedFragment());
        }
    }

    /** gbuffers_terrain, which replaces Chimera's terrain pipeline for solid and cutout layers. */
    void installTerrain(String name, PackProgramPlan programPlan) {
        PackPipelines.PackTerrain terrain = PackPipelines.buildTerrain(programPlan,
                terrainMaterial(), advancedResources(), storage);
        if (terrain == null) {
            if (report != null) {
                report.markRuntime(name,
                        ConformanceReport.RuntimeDisposition.IDENTITY_FALLBACK,
                        "PIPELINE_BUILD_FAILED");
            }
            logBuildFallback(name, "build failed");
            return;
        }
        pipelines.terrainRoute = terrain;
        pipelines.terrainPipeline = terrain.pipeline();
        if (!attachPackStoragePipeline(name, terrain.pipeline(), terrain.imageBindings())) {
            terrain.pipeline().cleanUp();
            pipelines.terrainRoute = null;
            pipelines.terrainPipeline = null;
            return;
        }
        ChimeraTerrainPipelines.setGeometryOverride(terrain.pipeline());
        putTerrainVariants(ChimeraEntityBridge.Family.TERRAIN, name, programPlan);
        // apart from the lane, as no frame should wait for what only measures
        pipelines.terrainDepthFirst = new DepthFirstPipelines(name, terrain, pass.terrainQueries,
                attachedVariants(name, false, terrainCompiler(programPlan), NO_WAIT), pipeline -> {
            String unattached = attachStorage(name, pipeline, terrain.imageBindings());
            if (unattached != null) throw new IllegalStateException(unattached);
        });
        if (report != null) {
            report.markRuntime(name,
                    ConformanceReport.RuntimeDisposition.INSTALLED, null);
        }
        LOGGER.debug("[chimera] pack gbuffers_terrain: ok (geometry, samplers={})",
                Arrays.toString(terrain.samplerSlots()));
        if (TRACE_TRANSITIONS) {
            LOGGER.info("[chimera] pack gbuffers_terrain converted fragment:\n{}", terrain.convertedFragment());
        }
        LOGGER.debug("[chimera] pack gbuffers_terrain: outputs={} dynamicAttachments={}",
                terrain.outputPlan() == null ? List.of(0) : terrain.outputPlan().targetSlots(),
                terrain.requiresDynamicAttachments());
    }

    /** gbuffers_water, on the host translucent terrain path. */
    void installWater(String name, PackProgramPlan programPlan) {
        PackPipelines.PackTerrain water = PackPipelines.buildTerrain(programPlan,
                terrainMaterial(), advancedResources(), storage);
        if (water == null) {
            if (report != null) {
                report.markRuntime(name,
                        ConformanceReport.RuntimeDisposition.IDENTITY_FALLBACK,
                        "PIPELINE_BUILD_FAILED");
            }
            logBuildFallback(name, "build failed");
            return;
        }
        pipelines.waterRoute = water;
        pipelines.waterPipeline = water.pipeline();
        if (!attachPackStoragePipeline(name, water.pipeline(), water.imageBindings())) {
            water.pipeline().cleanUp();
            pipelines.waterRoute = null;
            pipelines.waterPipeline = null;
            return;
        }
        ChimeraTerrainPipelines.setTranslucentOverride(water.pipeline());
        putTerrainVariants(ChimeraEntityBridge.Family.WATER, name, programPlan);
        if (report != null) {
            report.markRuntime(name,
                    ConformanceReport.RuntimeDisposition.INSTALLED, null);
        }
        LOGGER.debug("[chimera] pack gbuffers_water: ok (translucent, samplers={})",
                Arrays.toString(water.samplerSlots()));
        if (TRACE_TRANSITIONS) {
            LOGGER.info("[chimera] pack gbuffers_water converted fragment:\n{}",
                    water.convertedFragment());
        }
        LOGGER.debug("[chimera] pack gbuffers_water: outputs={} dynamicAttachments={}",
                water.outputPlan() == null ? List.of(0) : water.outputPlan().targetSlots(),
                water.requiresDynamicAttachments());
    }

    /** A sky program, one pipeline per native sky layout. */
    void installSky(String name, PackProgramPlan programPlan) {
        PackPipelines.PackSkyFamily sky = PackPipelines.buildSky(programPlan,
                advancedResources(), storage);
        if (sky == null) {
            markFamilyPipelineFallback(name, "SKY_PIPELINE_BUILD_FAILED");
            return;
        }
        if (name.equals("gbuffers_skybasic")) {
            pipelines.skyBasic = sky;
        } else {
            pipelines.skyTextured = sky;
        }
        boolean attached = true;
        for (var variant : sky.variants().values()) {
            attached &= attachPackStoragePipeline(name, variant.pipeline(), variant.imageBindings());
        }
        if (!attached) {
            sky.cleanUp();
            if (name.equals("gbuffers_skybasic")) pipelines.skyBasic = null;
            else pipelines.skyTextured = null;
            return;
        }
        markFamilyPipelineInstalled(name, "SKY_PIPELINE_INSTALLED");
        LOGGER.debug("[chimera] pack {}: ok (sky installed, native layouts={})", name, sky.variants().size());
    }

    void installCloud(String name, PackProgramPlan programPlan) {
        PackPipelines.PackSky cloud = PackPipelines.buildCloud(programPlan,
                advancedResources(), storage);
        if (cloud == null) {
            markFamilyPipelineFallback(name, "CLOUD_PIPELINE_BUILD_FAILED");
            return;
        }
        pipelines.cloud = cloud;
        if (!attachPackStoragePipeline(name, cloud.pipeline(), cloud.imageBindings())) {
            cloud.pipeline().cleanUp();
            pipelines.cloud = null;
            return;
        }
        markFamilyPipelineInstalled(name, "CLOUD_PIPELINE_INSTALLED");
        LOGGER.debug("[chimera] pack gbuffers_clouds: ok (cloud pipeline installed, samplers={})",
                Arrays.toString(cloud.samplerSlots()));
    }

    /** gbuffers_entities on the delayed entity model batch. */
    void installEntities(String name, PackProgramPlan programPlan) {
        PackPipelines.PackEntity entity = PackPipelines.buildEntity(programPlan,
                advancedResources(), storage);
        if (entity == null) {
            if (report != null) {
                report.markRuntime(name,
                        ConformanceReport.RuntimeDisposition.IDENTITY_FALLBACK,
                        "ENTITY_PIPELINE_BUILD_FAILED");
            }
            logBuildFallback(name, "ENTITY_PIPELINE_BUILD_FAILED");
            return;
        }
        pipelines.entity = entity;
        if (!attachPackStoragePipeline(name, entity.pipeline(), entity.imageBindings())) {
            entity.pipeline().cleanUp();
            pipelines.entity = null;
            return;
        }
        if (report != null) {
            report.markRuntime(name,
                    ConformanceReport.RuntimeDisposition.INSTALLED,
                    "ENTITY_VERTEX_FORMAT_EXTENDED");
            report.markRuntime(name,
                    ConformanceReport.RuntimeDisposition.INSTALLED,
                    "ENTITY_PIPELINE_INSTALLED");
            report.markRuntime(name,
                    ConformanceReport.RuntimeDisposition.INSTALLED,
                    "ENTITY_STATE_FIXED_TO_HOST");
            report.markRuntime(name,
                    ConformanceReport.RuntimeDisposition.INSTALLED,
                    "ENTITY_BATCH_ORIGIN_SPLIT");
        }
        LOGGER.debug("[chimera] pack gbuffers_entities: ok (entity pipeline installed, "
                + "stride={}, samplers={})",
                PackPipelines.drawnFormat(ChimeraVertexFormats.EXTENDED_ENTITY,
                        UniformRegistry.Stage.ENTITY, FamilyAdapterPlan.Family.ENTITY).getVertexSize(),
                Arrays.toString(entity.samplerSlots()));
        pipelines.laneVariants.put(ChimeraEntityBridge.Family.ENTITY,
                laneVariants(name, programPlan, UniformRegistry.Stage.ENTITY));
        if (TRACE_TRANSITIONS) {
            LOGGER.info("[chimera] pack gbuffers_entities converted vertex:\n{}",
                    entity.convertedVertex());
            LOGGER.info("[chimera] pack gbuffers_entities converted fragment:\n{}",
                    entity.convertedFragment());
        }
    }

    /** gbuffers_entities_translucent or gbuffers_spidereyes; the translucent program also gets its text layout. */
    void installWorldEntity(String name, PackProgramPlan programPlan) {
        PackPipelines.PackEntity entity = PackPipelines.buildEntityFamily(programPlan,
                advancedResources(), storage);
        if (entity == null) {
            markFamilyPipelineFallback(name, "ENTITY_PIPELINE_BUILD_FAILED");
            return;
        }
        if (name.equals("gbuffers_entities_translucent")) {
            pipelines.translucentEntity = entity;
        } else {
            pipelines.spiderEyes = entity;
        }
        if (!attachPackStoragePipeline(name, entity.pipeline(), entity.imageBindings())) {
            entity.pipeline().cleanUp();
            if (name.equals("gbuffers_entities_translucent")) {
                pipelines.translucentEntity = null;
            } else {
                pipelines.spiderEyes = null;
            }
            return;
        }
        markFamilyPipelineInstalled(name, name.equals("gbuffers_entities_translucent")
                ? "TRANSLUCENT_ENTITY_INSTALLED" : "SPIDER_EYES_INSTALLED");
        if (name.equals("gbuffers_entities_translucent")) {
            pipelines.translucentEntityText = buildLayoutVariant(name, programPlan,
                    DefaultVertexFormat.POSITION_COLOR_TEX_LIGHTMAP, "text");
            pipelines.laneVariants.put(ChimeraEntityBridge.Family.ENTITY_TRANSLUCENT,
                    laneVariants(name, programPlan, programPlan.familyAdapter().stage()));
        }
    }

    /** gbuffers_block: block-entity models, plus moving blocks on the block layout (Iris MOVING_BLOCK). */
    void installBlock(String name, PackProgramPlan programPlan) {
        PackPipelines.PackEntity block = PackPipelines.buildBlock(programPlan,
                advancedResources(), storage);
        if (block == null) {
            if (report != null) {
                report.markRuntime(name,
                        ConformanceReport.RuntimeDisposition.IDENTITY_FALLBACK,
                        "BLOCK_PIPELINE_BUILD_FAILED");
            }
            logBuildFallback(name, "BLOCK_PIPELINE_BUILD_FAILED");
            return;
        }
        pipelines.block = block;
        if (!attachPackStoragePipeline(name, block.pipeline(), block.imageBindings())) {
            block.pipeline().cleanUp();
            pipelines.block = null;
            return;
        }
        if (report != null) {
            report.markRuntime(name,
                    ConformanceReport.RuntimeDisposition.INSTALLED,
                    "FAMILY_ADAPTER_INSTALLED");
            report.markRuntime(name,
                    ConformanceReport.RuntimeDisposition.INSTALLED,
                    "ENTITY_VERTEX_FORMAT_EXTENDED");
            report.markRuntime(name,
                    ConformanceReport.RuntimeDisposition.INSTALLED,
                    "BLOCK_ENTITY_ID_DEFAULTED");
            report.markRuntime(name,
                    ConformanceReport.RuntimeDisposition.INSTALLED,
                    "ENTITY_STATE_FIXED_TO_HOST");
        }
        LOGGER.debug("[chimera] pack gbuffers_block: ok (block adapter installed, "
                + "stride={}, samplers={})",
                PackPipelines.drawnFormat(ChimeraVertexFormats.EXTENDED_ENTITY,
                        UniformRegistry.Stage.BLOCK, FamilyAdapterPlan.Family.BLOCK).getVertexSize(),
                Arrays.toString(block.samplerSlots()));
        pipelines.movingBlock = buildLayoutVariant(name, programPlan, DefaultVertexFormat.BLOCK, "moving_block");
        pipelines.laneVariants.put(ChimeraEntityBridge.Family.BLOCK,
                laneVariants(name, programPlan, UniformRegistry.Stage.BLOCK));
    }

    /** {@code name}'s program as other vertex stages draw it, each build attached as the lane's own pipeline is. */
    private LaneVariants laneVariants(String name, PackProgramPlan programPlan, UniformRegistry.Stage stage) {
        PackAdvancedResourcePlan advanced = advancedResources();
        return attachedVariants(name, false, variant -> PackPipelines.compileVertexVariant(programPlan, stage,
                "pack_" + name + "_instanced", variant, advanced, storage));
    }

    /** {@code name}'s terrain or water program as other vertex stages draw it, for {@code lane}. */
    private void putTerrainVariants(ChimeraEntityBridge.Family lane, String name, PackProgramPlan programPlan) {
        LaneVariants.Compiler compiler = terrainCompiler(programPlan);
        pipelines.laneVariants.put(lane, attachedVariants(name, false, compiler));
        pipelines.batches.put(lane == ChimeraEntityBridge.Family.WATER ? ChimeraEntityBridge.Family.WATER_BATCH
                : ChimeraEntityBridge.Family.TERRAIN_BATCH,
                new BatchProgram(attachedVariants(name, false, compiler, NO_WAIT)));
        // the game's first pack loads before any mod is constructed, and so before ShipPasses has its drawer
        if (!SableMod.supported()) return;
        // apart from the lane, whose builds go when Flywheel's shaders change
        pipelines.ships.put(lane == ChimeraEntityBridge.Family.WATER ? ShipLane.WATER : ShipLane.TERRAIN,
                attachedVariants(name, false, compiler, NO_WAIT));
    }

    private LaneVariants.Compiler terrainCompiler(PackProgramPlan programPlan) {
        PackAdvancedResourcePlan advanced = advancedResources();
        return variant -> PackPipelines.compileTerrainVariant(programPlan, variant, advanced, storage);
    }

    private LaneVariants attachedVariants(String name, boolean layers, LaneVariants.Compiler compiler) {
        return attachedVariants(name, layers, compiler, LoadWait.GAME);
    }

    private LaneVariants attachedVariants(String name, boolean layers, LaneVariants.Compiler compiler,
                                          LoadWait wait) {
        return new LaneVariants(variant -> {
            Supplier<? extends PackPipelines.RoutedPipeline> compiled = compiler.compile(variant);
            return () -> {
                PackPipelines.RoutedPipeline built = compiled.get();
                String unattached = attachStorage(name, built.pipeline(), built.imageBindings());
                if (variant.depthOnly()) {
                    pass.images.programImages.computeIfPresent(built.pipeline(),
                            (pipeline, images) -> images.forDepthOnly());
                }
                if (unattached != null) {
                    pass.images.programImages.remove(built.pipeline());
                    built.pipeline().cleanUp();
                    throw new IllegalStateException("the pack's storage buffers did not attach (" + unattached + ")");
                }
                return built;
            };
        }, layers, wait, pass.images.programImages::remove);
    }

    /**
     * gbuffers_block_translucent: block entities' translucent models and text (Iris BE_TRANSLUCENT, TEXT_BE).
     * A layout that fails to build keeps its host draw.
     */
    void installBlockTranslucent(String name, PackProgramPlan programPlan) {
        PackPipelines.PackEntity models = PackPipelines.buildEntityFamily(programPlan,
                advancedResources(), storage);
        if (models != null && !attachPackStoragePipeline(name, models.pipeline(), models.imageBindings())) {
            models.pipeline().cleanUp();
            models = null;
        }
        pipelines.blockTranslucent = models;
        if (models != null) {
            pipelines.laneVariants.put(ChimeraEntityBridge.Family.BLOCK_TRANSLUCENT,
                    laneVariants(name, programPlan, UniformRegistry.Stage.BLOCK));
        }
        pipelines.blockTranslucentText = buildLayoutVariant(name, programPlan,
                DefaultVertexFormat.POSITION_COLOR_TEX_LIGHTMAP, "text");
        if (models == null && pipelines.blockTranslucentText == null) {
            markFamilyPipelineFallback(name, "BLOCK_TRANSLUCENT_PIPELINE_BUILD_FAILED");
            return;
        }
        markFamilyPipelineInstalled(name, "BLOCK_TRANSLUCENT_INSTALLED");
    }

    /** gbuffers_damagedblock on the crumbling overlay's widened block layout. */
    void installDamagedBlock(String name, PackProgramPlan programPlan) {
        PackPipelines.PackEntity damaged = PackPipelines.buildDamagedBlock(programPlan,
                advancedResources(), storage);
        if (damaged == null) {
            markFamilyPipelineFallback(name, "DAMAGED_BLOCK_PIPELINE_BUILD_FAILED");
            return;
        }
        if (!attachPackStoragePipeline(name, damaged.pipeline(), damaged.imageBindings())) {
            damaged.pipeline().cleanUp();
            return;
        }
        pipelines.damagedBlock = damaged;
        pipelines.laneVariants.put(ChimeraEntityBridge.Family.DAMAGED_BLOCK,
                laneVariants(name, programPlan, programPlan.familyAdapter().stage()));
        markFamilyPipelineInstalled(name, "DAMAGED_BLOCK_INSTALLED");
    }

    /** gbuffers_beaconbeam on the beam's block layout, widened as Iris widens it to TERRAIN. */
    void installBeaconBeam(String name, PackProgramPlan programPlan) {
        PackPipelines.PackParticle beam = PackPipelines.buildHostLayout(programPlan,
                advancedResources(), storage);
        if (beam == null) {
            markFamilyPipelineFallback(name, "BEACON_BEAM_PIPELINE_BUILD_FAILED");
            return;
        }
        if (!attachPackStoragePipeline(name, beam.pipeline(), beam.imageBindings())) {
            beam.pipeline().cleanUp();
            return;
        }
        pipelines.beaconBeam = beam;
        markFamilyPipelineInstalled(name, "BEACON_BEAM_PIPELINE_INSTALLED");
    }

    /** gbuffers_hand or gbuffers_hand_water, one pipeline per native hand mesh shape. */
    void installHand(String name, PackProgramPlan programPlan) {
        var hand = PackPipelines.buildHand(programPlan,
                advancedResources(),
                storage);
        if (hand == null) {
            markFamilyPipelineFallback(name, "HAND_PIPELINE_BUILD_FAILED");
        } else {
            boolean ready = true;
            for (var variant : hand.variants().values()) {
                if (!attachPackStoragePipeline(name, variant.pipeline(), variant.imageBindings())) {
                    ready = false;
                    break;
                }
            }
            if (!ready) { hand.cleanUp(); return; }
            if (name.equals("gbuffers_hand")) pipelines.hand = hand;
            else pipelines.handWater = hand;
            markFamilyPipelineInstalled(name, "HAND_TWO_PHASE_INSTALLED");
        }
    }

    /** gbuffers_particles on the host particle format. */
    void installParticles(String name, PackProgramPlan programPlan) {
        PackPipelines.PackParticle particle = PackPipelines.buildParticle(programPlan,
                advancedResources(), storage);
        if (particle == null) {
            if (report != null) {
                report.markRuntime(name,
                        ConformanceReport.RuntimeDisposition.IDENTITY_FALLBACK,
                        "PARTICLE_PIPELINE_BUILD_FAILED");
            }
            logBuildFallback(name, "PARTICLE_PIPELINE_BUILD_FAILED");
            return;
        }
        pipelines.particle = particle;
        if (!attachPackStoragePipeline(name, particle.pipeline(), particle.imageBindings())) {
            particle.pipeline().cleanUp();
            pipelines.particle = null;
            return;
        }
        if (report != null) {
            report.markRuntime(name,
                    ConformanceReport.RuntimeDisposition.INSTALLED,
                    "FAMILY_ADAPTER_INSTALLED");
            report.markRuntime(name,
                    ConformanceReport.RuntimeDisposition.INSTALLED,
                    "PARTICLE_STATE_FIXED_TO_HOST");
        }
        LOGGER.debug("[chimera] pack gbuffers_particles: ok (particle adapter installed, "
                + "stride={}, samplers={})",
                PackPipelines.particleFormat().getVertexSize(),
                Arrays.toString(particle.samplerSlots()));
    }

    /** gbuffers_particles_translucent on the host particle format. */
    void installTranslucentParticles(String name, PackProgramPlan programPlan) {
        PackPipelines.PackParticle particle = PackPipelines.buildParticleFamily(programPlan,
                PackPipelines.particleFormat(), advancedResources(), storage);
        if (particle == null) {
            markFamilyPipelineFallback(name, "PARTICLE_PIPELINE_BUILD_FAILED");
            return;
        }
        pipelines.translucentParticle = particle;
        if (!attachPackStoragePipeline(name, particle.pipeline(), particle.imageBindings())) {
            particle.pipeline().cleanUp();
            pipelines.translucentParticle = null;
            return;
        }
        markFamilyPipelineInstalled(name, "PARTICLE_TRANSLUCENT_INSTALLED");
    }

    boolean attachPackStoragePipeline(String program, GraphicsPipeline pipeline,
            ProgramImageBindingManifest manifest) {
        String reason = attachStorage(program, pipeline, manifest);
        if (reason == null) {
            return true;
        }
        if (report != null) {
            report.markRuntime(program,
                    ConformanceReport.RuntimeDisposition.IDENTITY_FALLBACK,
                    reason);
        }
        LOGGER.warn("[chimera] pack {}: fallback=IDENTITY ({})", program, reason);
        return false;
    }

    /**
     * Binds {@code pipeline}'s images and the pack's storage buffers without reporting, for a variant whose failure
     * leaves {@code program} itself installed; why the buffers did not attach, or null.
     */
    private String attachStorage(String program, GraphicsPipeline pipeline, ProgramImageBindingManifest manifest) {
        pass.images.programImages.put(pipeline, ProgramImages.of(program, manifest,
                pass.shadowPass.shadowSamplerSymbols(program)));
        if (storage == null || plan == null || plan.advancedResources().storageBuffers(program).isEmpty()) {
            return null;
        }
        return storage.attachPipeline(pipeline, program) ? null : storage.failureReason(program);
    }

    /** Whether the pack's cloud program is active and draws nothing. */
    boolean authoredCloudDrawsNothing(String name) {
        return plan != null && plan.cloudRunsEmpty(name);
    }

    /**
     * The program on another host layout, sharing its descriptors and outputs; without it those draws stay
     * host-drawn or out of the shadow map.
     */
    PackPipelines.PackEntity buildLayoutVariant(String name, PackProgramPlan programPlan, VertexFormat host,
                                                String layout) {
        PackPipelines.PackEntity variant = PackPipelines.buildLayoutVariant(programPlan, host, layout,
                advancedResources(), storage);
        if (variant == null) {
            LOGGER.warn("[chimera] pack {}: {} layout variant unavailable", name, layout);
            return null;
        }
        String unattached = attachStorage(name, variant.pipeline(), variant.imageBindings());
        if (unattached != null) {
            LOGGER.warn("[chimera] pack {}: {} layout variant unavailable ({})", name, layout, unattached);
            variant.pipeline().cleanUp();
            return null;
        }
        LOGGER.debug("[chimera] pack {}: {} layout variant installed (stride={})", name, layout,
                PackPipelines.drawnFormat(ChimeraVertexFormats.extendedLayout(host),
                        programPlan.familyAdapter().stage(), programPlan.familyAdapter().family()).getVertexSize());
        return variant;
    }

    /**
     * Builds the host-layout lanes one program serves, world lane first. A lane that fails leaves its draws to
     * the host, or out of the shadow map for a shadow lane.
     */
    void installHostLayoutLanes(String name, PackProgramPlan programPlan) {
        PackAdvancedResourcePlan advanced = advancedResources();
        for (HostLayoutLane lane : HostLayoutLane.forProgram(name)) {
            PackPipelines.PackParticle built = switch (lane) {
                case WEATHER -> PackPipelines.buildParticleFamily(programPlan, DefaultVertexFormat.PARTICLE, advanced,
                        storage);
                case HAND_GLINT -> PackPipelines.buildHandGlint(programPlan, advanced, storage);
                default -> PackPipelines.buildHostLayout(programPlan, advanced, storage);
            };
            if (built == null) {
                if (lane.pass() == HostLayoutLane.Pass.HAND) {
                    LOGGER.warn("[chimera] pack {}: {} variant unavailable; that draw stays host-drawn", name,
                            lane.name().toLowerCase(Locale.ROOT));
                    continue;
                }
                markFamilyPipelineFallback(name, lane + "_PIPELINE_BUILD_FAILED");
                return;
            }
            if (!attachPackStoragePipeline(name, built.pipeline(), built.imageBindings())) {
                // attachPackStoragePipeline has reported this fallback
                built.pipeline().cleanUp();
                if (lane.pass() == HostLayoutLane.Pass.HAND) continue;
                return;
            }
            pipelines.hostLayout.put(lane.family(), built);
            if (lane.pass() == HostLayoutLane.Pass.HAND) {
                LOGGER.debug("[chimera] pack {}: {} variant installed", name, lane.name().toLowerCase(Locale.ROOT));
            } else {
                markFamilyPipelineInstalled(name, lane + "_PIPELINE_INSTALLED");
            }
        }
    }

    void markFamilyPipelineInstalled(String name, String deviation) {
        if (report != null) {
            report.markRuntime(name,
                    ConformanceReport.RuntimeDisposition.INSTALLED, deviation);
        }
        if (storage != null) {
            storage.markPipelineInstalled(name);
        }
        LOGGER.debug("[chimera] pack {}: ok ({})", name, deviation);
    }

    /** Records a program that will not run; one the pack switched off, or Iris would skip too, logs at debug. */
    void markFamilyPipelineFallback(String name, String reason) {
        if (report != null) {
            report.markRuntime(name,
                    ConformanceReport.RuntimeDisposition.IDENTITY_FALLBACK, reason);
        }
        ConformanceReport.ProgramReport row = report == null ? null : report.program(name);
        if (row != null && SkippedPrograms.expected(row)) {
            LOGGER.debug("[chimera] pack {}: fallback=IDENTITY ({})", name, reason);
        } else {
            logBuildFallback(name, reason);
        }
    }

    /** Warns of a fallback unless its build failure already warned, so one failure is one line in latest.log. */
    private static void logBuildFallback(String name, String reason) {
        if (PackFailureNotices.current().stream().anyMatch(failure -> failure.subject().equals(name))) {
            LOGGER.debug("[chimera] pack {}: fallback=IDENTITY ({})", name, reason);
        } else {
            LOGGER.warn("[chimera] pack {}: fallback=IDENTITY ({})", name, reason);
        }
    }
}
