// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** The load-time plan for the active pack variant. */
public record PackPlan(
        PackConfig.PackConfigData config,
        List<PackProgramPlan> programs,
        PackEntityIdResolver entityIds,
        PackSettingsPlan settings,
        PackResolutionPlan resolution,
        PackResourcePlan resources,
        TerrainMaterialPlan terrainMaterial,
        PackAdvancedResourcePlan advancedResources
) {
    public PackPlan(PackConfig.PackConfigData config, List<PackProgramPlan> programs) {
        this(config, programs, PackEntityIdResolver.empty(),
                PackSettingsPlan.empty(), PackResolutionPlan.empty(), PackResourcePlan.empty(), null,
                PackAdvancedResourcePlan.empty());
    }

    public PackPlan(
            PackConfig.PackConfigData config,
            List<PackProgramPlan> programs,
            PackEntityIdResolver entityIds,
            PackSettingsPlan settings,
            PackResolutionPlan resolution,
            PackResourcePlan resources,
            PackAdvancedResourcePlan advancedResources
    ) {
        this(config, programs, entityIds, settings, resolution, resources, null, advancedResources);
    }

    public PackPlan {
        programs = programs == null ? List.of() : programs.stream()
                .filter(value -> value != null)
                .sorted(Comparator.comparing(PackProgramPlan::name))
                .toList();
        entityIds = entityIds == null ? PackEntityIdResolver.empty() : entityIds;
        settings = settings == null ? PackSettingsPlan.empty() : settings;
        resolution = resolution == null ? PackResolutionPlan.empty() : resolution;
        resources = resources == null ? PackResourcePlan.empty() : resources;
        terrainMaterial = terrainMaterial == null ? deriveTerrainMaterial(programs) : terrainMaterial;
        advancedResources = advancedResources == null
                ? PackAdvancedResourcePlan.empty() : advancedResources;
    }

    /** Which of Distant Horizons' LODs the pack draws; none while it does not see Distant Horizons. */
    public LodPlan lods() {
        return LodPlan.of(this);
    }

    /** Whether the pack asks for Flywheel's see-through parts in depth order. */
    public boolean instancesInDepthOrder() {
        return settings.colorwheel().depthOrder();
    }

    /**
     * Whether the pack blends a see-through entity, by the blend its program's first output gets. A program that
     * writes data there for later passes turns blending off, as it would spoil the data, and so draws a mod's
     * see-through faces solid. True without a program, as the host then draws.
     */
    public boolean blendsSeeThroughEntities() {
        PackProgramPlan entities = program("gbuffers_entities_translucent");
        // a program whose planning failed has no outputs
        if (entities == null || !entities.executable()) return true;
        return firstOutputBlends(entities.blendPlan(), entities.geometryOutputPlan().targetSlots());
    }

    static boolean firstOutputBlends(PackBlendPlan blend, List<Integer> targets) {
        PackBlendPlan.Mode[] modes = blend.attachments(targets);
        return modes == null || modes.length == 0 || modes[0] == null || modes[0].enabled();
    }

    public PackProgramPlan program(String name) {
        for (PackProgramPlan program : programs) {
            if (program.name().equals(name)) {
                return program;
            }
        }
        return null;
    }

    /** Whether to build {@code name}'s pipeline; the probe and the runtime both ask here, so they agree. */
    public boolean shouldAttempt(String name) {
        PackProgramPlan program = program(name);
        return program != null && program.executable() && resolution.shouldAttempt(name)
                && resources.programAllowed(name)
                && !advancedResources.declaresUnplannedResource(name)
                && advancedResources.imagesServable(name)
                && (!advancedResources.bufferDependentPrograms().contains(name)
                || advancedResources.storageBufferProgramSupported(name))
                && (!advancedResources.customImageFeaturePrograms().contains(name)
                || advancedResources.capabilityPossible());
    }

    public String selectedDimension() {
        return resolution.selectedDimension();
    }

    public String selectedSourceFolder() {
        return resolution.selectedSourceFolder();
    }

    public int aliasCount() {
        return resolution.aliases().size();
    }

    public int disabledProgramCount() {
        return resolution.disabledPrograms().size();
    }

    public int missingProgramCount() {
        return resolution.missingPrograms().size();
    }

    public String settingsFingerprint() {
        return settings.fingerprint();
    }

    public String resolutionFingerprint() {
        return resolution.fingerprint();
    }

    /** Smoothing and custom scalar settings for the pack session. */
    public PackRuntimeSettings runtimeSettings() {
        return settings.runtimeSettings();
    }

    /** The settings plan's preprocessor defines, for sources read after the plan is built: pass computes, id maps. */
    public Map<String, String> settingsPreprocessorDefines() {
        return settings.preprocessorDefines();
    }

    /** The {@code iris.features.required} flags Chimera cannot provide; Iris refuses such a pack. */
    public Set<String> unsupportedRequiredFeatures() {
        return settings.unsupportedRequiredFeatures();
    }

    /** Option names a {@code chimera.option.*} JVM property sets, whose values override the source defaults. */
    public Set<String> settingsOverriddenNames() {
        return settings.overriddenNames();
    }

    /** The defines a prepared source keeps as {@code #define} lines (PackSettingsPlan.lockedDefineNames). */
    public Set<String> settingsLockedDefineNames() {
        return settings.lockedDefineNames();
    }

    /**
     * Whether the pack switches a program or pass off. A compute-only pass has no resolved program, so its switch
     * is read directly; Iris then reads none of its files.
     */
    public boolean isProgramDisabled(String name) {
        PackProgramResolution value = resolution.resolution(name);
        if (value != null) return !value.enabled();
        return !settings.enabled(selectedSourceFolder(), name);
    }

    /**
     * Whether {@code name} runs as a cloud program whose selected branch draws nothing, so the runtime skips the
     * host cloud draw as Iris draws no fragment. A disabled, aliased or refused program falls back instead.
     */
    public boolean cloudRunsEmpty(String name) {
        PackProgramPlan program = program(name);
        return program != null && program.cloudDrawsNothing() && !isProgramDisabled(name)
                && !isProgramAlias(name) && resources().programAllowed(name);
    }

    /**
     * Iris's {@code clouds} directive, "off", "fast" or "fancy", or null to leave the player's setting. "false"
     * also reads as "off", which Iris ignores, since packs write it to hide vanilla clouds.
     */
    public String cloudSetting() {
        String value = settings.propertyValues().get("clouds");
        if (value == null) return null;
        String trimmed = value.trim();
        if (trimmed.equals("false")) return "off";
        return trimmed.equals("off") || trimmed.equals("fast") || trimmed.equals("fancy") ? trimmed : null;
    }

    /** Which parts of Minecraft's sky the pack keeps (Iris sun, moon, stars and sky, all default on). */
    public SkyDirectives skyDirectives() {
        return SkyDirectives.fromProperties(settings.propertyValues());
    }

    /** Whether the pack's rain and snow fall, splash and write depth (Iris weather and rain.depth). */
    public WeatherDirectives weatherDirectives() {
        Map<String, String> properties = new HashMap<>(settings.propertyValues());
        // either switch may be an option, which Iris's preprocessor writes out before it reads the value
        properties.computeIfPresent("weather",
                (key, value) -> PackConditionals.expandMacros(value, settings.propertyMacros()));
        return WeatherDirectives.fromProperties(properties);
    }

    /** Which entities and block entities the pack lets cast shadows (Iris shadowEntities and related keys). */
    public ShadowCasterDirectives shadowCasters() {
        return ShadowCasterDirectives.fromProperties(settings.propertyValues());
    }

    /** How terrain vertex colours carry block lighting (Iris oldLighting, separateAo, ambientOcclusionLevel). */
    public TerrainShadingDirectives terrainShading() {
        return TerrainShadingDirectives.fromProperties(settings.propertyValues(),
                (config == null ? PackDirectives.DEFAULTS : config.directives()).ambientOcclusionLevel());
    }

    /** Whether heldBlockLightValue takes the brighter hand (Iris oldHandLight, default on). */
    public HandLightDirectives handLight() {
        return HandLightDirectives.fromProperties(settings.propertyValues());
    }

    /** Which of Minecraft's screen overlays the pack keeps (Iris vignette and underwaterOverlay, default off). */
    public ScreenOverlayDirectives screenOverlays() {
        return ScreenOverlayDirectives.fromProperties(settings.propertyValues());
    }

    /** Whether the camera culls what lies outside its view frustum (Iris frustum.culling, default on). */
    public CullingDirectives cullingDirectives() {
        return CullingDirectives.fromProperties(settings.propertyValues());
    }

    /** Where particles draw against the deferred passes (Iris particles.ordering and its older keys). */
    public ParticleDirectives particleDirectives() {
        return settings.particleDirectives();
    }

    /**
     * Whether the pack converts to the player's colour space itself (supportsColorCorrection). It reads
     * currentColorSpace, and Iris's converter leaves its image alone.
     */
    public boolean supportsColorCorrection() {
        return settings.supportsColorCorrection();
    }

    /**
     * How the shadow pass culls its casters, from Iris's shadow.culling, the shadow distances and whether the
     * shadow program has a geometry stage.
     */
    public ShadowCullingPlan shadowCulling() {
        PackConfig.ShadowSettings shadow = config != null ? config.shadowSettings()
                : new PackConfig.ShadowSettings(PackConfig.DEFAULT_SHADOW_MAP_RESOLUTION,
                        PackConfig.DEFAULT_SHADOW_DISTANCE, Map.of(), List.of());
        PackProgramPlan program = program("shadow");
        return ShadowCullingPlan.of(settings.propertyValues(), shadow,
                program != null && program.stages().containsKey("geometry"));
    }

    /**
     * The programs that take part in the frame. As in Iris, a program the pack switches off neither runs nor counts
     * as a producer.
     */
    public List<PackProgramPlan> activePrograms() {
        return programs().stream().filter(program -> !isProgramDisabled(program.name())).toList();
    }

    public boolean isProgramAlias(String name) {
        PackProgramResolution value = resolution.resolution(name);
        return value != null && !value.requestedProgram().equals(value.selectedProgram());
    }

    public PackResourcePlan resources() {
        return resources;
    }

    /**
     * The shadowcolor targets shadow programs sample themselves, not through a pack texture in their place; the
     * shadow map copies them as the pass opens.
     */
    public Set<Integer> shadowPassColorReads() {
        Set<Integer> reads = new TreeSet<>();
        for (PackProgramPlan program : programs) {
            if (!program.executable() || program.interfacePlan() == null
                    || !FamilyAdapterRegistry.isShadowFamily(program.name())) {
                continue;
            }
            List<String> unread = program.interfacePlan().deviations();
            Set<String> sampled = new HashSet<>();
            program.interfacePlan().samplers().stream().map(UniformRegistry.SamplerBinding::name)
                    .filter(name -> !unread.contains("SAMPLER_DECLARATION_UNUSED:" + name)).forEach(sampled::add);
            for (PackResourceBinding binding : resources.bindings(program.name())) {
                int index = PackResourcePlan.shadowColorIndex(binding.resourceKey());
                if (binding.kind() == PackResourceKind.SHADOW_COLOR && index >= 0
                        && sampled.contains(binding.sampler())) {
                    reads.add(index);
                }
            }
        }
        return Collections.unmodifiableSet(reads);
    }

    public PackAdvancedResourcePlan advancedResources() {
        return advancedResources;
    }

    /** The one terrain layout selected for every chunk buffer in this session. */
    public TerrainMaterialPlan terrainMaterial() {
        return terrainMaterial;
    }

    /** Merged from the chunk programs; Colorwheel's draw only instances and dh_* LODs, neither from chunk vertices. */
    private static TerrainMaterialPlan deriveTerrainMaterial(List<PackProgramPlan> values) {
        TerrainMaterialPlan result = TerrainMaterialPlan.legacy();
        if (values != null) {
            for (PackProgramPlan value : values) {
                if (value != null && !ColorwheelProgram.isColorwheel(value.name())
                        && !LodProgram.isLod(value.name())) {
                    result = result.merge(value.terrainMaterial());
                }
            }
        }
        return result;
    }
}
