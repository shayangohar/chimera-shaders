// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** A pack's shaders.properties settings, read by ShadersPropertiesReader, and the option defaults its sources hold. */
record PackSettingsPlan(
        Map<String, Option> options,
        Map<String, String> defaults,
        Map<String, Profile> profiles,
        Map<String, String> propertyValues,
        Map<String, Boolean> programEnabled,
        Set<String> requiredFeatures,
        Set<String> optionalFeatures,
        Set<String> unsupportedRequiredFeatures,
        List<String> deviations,
        String activeProfile,
        PackRuntimeSettings runtimeSettings,
        Map<String, PackResourceDeclaration> resourceDeclarations,
        Map<String, Integer> samplerSlots,
        boolean samplerSlotsFinalized,
        // macros in force at the end of shaders.properties, option values included; Iris expands them
        // throughout the file
        Map<String, String> propertyMacros,
        // resolved during the parse, since propertyValues is sorted and Iris applies these keys in file order
        ParticleDirectives particleDirectives,
        ColorwheelProperties colorwheel
) {
    private static final Gson JSON = new GsonBuilder().disableHtmlEscaping().create();
    // a directive's name follows its '#' directly; PropertiesPreprocessor reads "# define" as a comment
    static final Pattern DEFINE = Pattern.compile(
            "^\\s*#define\\s+([A-Za-z_]\\w*)(?:\\s+(.*?))?\\s*$");
    static final Pattern COMMENTED_DEFINE = Pattern.compile(
            "^\\s*//\\s*#\\s*define\\s+([A-Za-z_]\\w*)(?:\\s+(.*?))?\\s*$");
    private static final Pattern CONST = Pattern.compile(
            "^\\s*const\\s+(int|float|bool)\\s+([A-Za-z_]\\w*)\\s*=\\s*([^;]+);\\s*(.*)$");
    private static final Pattern OPTION_VALUES = Pattern.compile("\\[([^]]*)]");
    private static final Pattern SAFE_OVERRIDE_VALUE = Pattern.compile(
            "[-+]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][-+]?\\d+)?[fF]?|true|false",
            Pattern.CASE_INSENSITIVE);

    PackSettingsPlan {
        options = immutableOptions(options);
        defaults = immutableMap(defaults);
        propertyMacros = immutableMap(propertyMacros);
        profiles = immutableProfiles(profiles);
        propertyValues = immutableMap(propertyValues);
        programEnabled = programEnabled == null
                ? Map.of() : Collections.unmodifiableMap(new TreeMap<>(programEnabled));
        requiredFeatures = immutableSet(requiredFeatures);
        optionalFeatures = immutableSet(optionalFeatures);
        unsupportedRequiredFeatures = immutableSet(unsupportedRequiredFeatures);
        deviations = deviations == null ? List.of() : deviations.stream().distinct().sorted().toList();
        activeProfile = activeProfile == null || activeProfile.isBlank() ? "default" : activeProfile;
        runtimeSettings = runtimeSettings == null ? PackRuntimeSettings.empty() : runtimeSettings;
        resourceDeclarations = resourceDeclarations == null
                ? Map.of() : Collections.unmodifiableMap(new TreeMap<>(resourceDeclarations));
        samplerSlots = samplerSlots == null
                ? Map.of() : Collections.unmodifiableMap(new TreeMap<>(samplerSlots));
        particleDirectives = particleDirectives == null ? ParticleDirectives.DEFAULTS : particleDirectives;
        colorwheel = colorwheel == null ? ColorwheelProperties.empty() : colorwheel;
    }

    /** Settings without a colorwheel.properties. */
    PackSettingsPlan(Map<String, Option> options, Map<String, String> defaults, Map<String, Profile> profiles,
                     Map<String, String> propertyValues, Map<String, Boolean> programEnabled,
                     Set<String> requiredFeatures, Set<String> optionalFeatures,
                     Set<String> unsupportedRequiredFeatures, List<String> deviations, String activeProfile,
                     PackRuntimeSettings runtimeSettings, Map<String, PackResourceDeclaration> resourceDeclarations,
                     Map<String, Integer> samplerSlots, boolean samplerSlotsFinalized,
                     Map<String, String> propertyMacros, ParticleDirectives particleDirectives) {
        this(options, defaults, profiles, propertyValues, programEnabled, requiredFeatures, optionalFeatures,
                unsupportedRequiredFeatures, deviations, activeProfile, runtimeSettings, resourceDeclarations,
                samplerSlots, samplerSlotsFinalized, propertyMacros, particleDirectives, null);
    }

    static PackSettingsPlan empty() {
        return new PackSettingsPlan(Map.of(), Map.of(), Map.of(), Map.of(), Map.of(),
                Set.of(), Set.of(), Set.of(), List.of(), "default", PackRuntimeSettings.empty(),
                Map.of(), Map.of(), false, Map.of(), null, null);
    }

    static PackSettingsPlan parse(List<PackProgram> programs, Path shadersDir) {
        return parse(programs, shadersDir, systemOptionOverrides(), PackOptionEnvironment.defaults(shadersDir));
    }

    /**
     * Parses settings with JVM overrides for names the sources do not declare; declared options are already
     * edited into the sources.
     */
    static PackSettingsPlan parse(
            List<PackProgram> programs,
            Path shadersDir,
            Map<String, String> explicitOverrides,
            PackOptionEnvironment environment
    ) {
        Map<String, Option> options = new TreeMap<>();
        Map<String, String> defaults = new TreeMap<>();
        List<String> deviations = new ArrayList<>();
        // only entry sources set pack-wide defaults; an included library's macros stay local to its includer
        for (Map.Entry<String, String> file : entrySourceFiles(programs, shadersDir).entrySet()) {
            collectSourceOptions(file.getValue(), file.getKey(), options, defaults, deviations);
        }

        Map<String, String> overrides = normalizeOverrides(explicitOverrides, deviations);
        // a true toggle override becomes the plain define "1"; a false one leaves the macro undefined, locked out
        // of the source as an overridden name with no value
        Set<String> disabled = applyToggleOverrides(overrides);
        for (Map.Entry<String, String> override : overrides.entrySet()) {
            options.put(override.getKey(), new Option(override.getKey(), "chimera.option",
                    override.getValue(), List.of(), "chimera.option"));
            deviations.add("PACK_OPTION_OVERRIDE:" + override.getKey());
        }
        overrides.keySet().removeAll(disabled);
        defaults.putAll(overrides);
        defaults.keySet().removeAll(disabled);

        Map<String, Profile> profiles = new TreeMap<>();
        // file order until the plan sorts it; the particle directives depend on that order
        Map<String, String> properties = new LinkedHashMap<>();
        Map<String, Boolean> programEnabled = new TreeMap<>();
        Set<String> required = new TreeSet<>();
        Set<String> optional = new TreeSet<>();
        List<PackRuntimeSettings.Declaration> customValues = new ArrayList<>();
        Map<String, PackResourceDeclaration> resourceDeclarations = new TreeMap<>();
        Path propertyFile = shadersDir == null ? null : shadersDir.resolve("shaders.properties");
        Map<String, String> macros = mergedConditionMacros(environment.macros(), overrides, disabled);
        ColorwheelProperties colorwheel = ColorwheelProperties.read(shadersDir, macros);
        if (propertyFile != null && Files.isRegularFile(propertyFile)) {
            Set<String> toggles = new TreeSet<>(environment.toggles());
            toggles.addAll(disabled);
            macros = ShadersPropertiesReader.read(propertyFile, options, defaults, profiles, properties, programEnabled,
                    required, optional, customValues, resourceDeclarations, deviations, macros, toggles);
            AdvancedImageDeclarations.dropImagesPastIrisLimit(properties, deviations);
            dropMissingTextures(resourceDeclarations, shadersDir, deviations);
        }
        // Iris drops the matching profile's !program.NAME programs whatever their own switch says
        environment.disabledPrograms().forEach(program -> programEnabled.put(program, false));
        // a pack's own TAA jitter, held in a custom uniform, reads zero while DLSS jitters
        for (int i = 0; i < customValues.size(); i++) {
            PackRuntimeSettings.Declaration value = customValues.get(i);
            if (!environment.zeroedUniforms().contains(value.name())) continue;
            customValues.set(i, new PackRuntimeSettings.Declaration(value.exposed(), value.type(), value.name(),
                    zero(value.type())));
            deviations.add("DLSS_UNIFORM_OVERRIDE:" + value.name());
        }
        Set<String> unsupportedRequired = unsupportedFeatures(required, deviations);
        PackRuntimeSettings runtimeSettings = PackRuntimeSettings.build(
                customValues, deviations, BiomeIds.constants());
        return new PackSettingsPlan(options, defaults, profiles, properties, programEnabled,
                required, optional, unsupportedRequired, runtimeSettings.deviations(), "default",
                runtimeSettings, resourceDeclarations, Map.of(), false, macros,
                ParticleDirectives.fromOrderedProperties(properties), colorwheel);
    }

    /** Zero as an expression of a custom uniform's {@code type}. */
    private static String zero(String type) {
        return switch (type) {
            case "bool" -> "false";
            case "int" -> "0";
            case "vec2" -> "vec2(0.0, 0.0)";
            case "vec3" -> "vec3(0.0, 0.0, 0.0)";
            case "vec4" -> "vec4(0.0, 0.0, 0.0, 0.0)";
            default -> "0.0";
        };
    }

    /** The programs' fragment and vertex sources by relative path; the first program by name wins a path. */
    private static Map<String, String> entrySourceFiles(List<PackProgram> programs, Path shadersDir) {
        Map<String, String> sourceFiles = new TreeMap<>();
        if (programs == null) {
            return sourceFiles;
        }
        for (PackProgram program : programs.stream()
                .filter(value -> value != null)
                .sorted(Comparator.comparing(PackProgram::name))
                .toList()) {
            Path sourceRoot = program.sourceRoot() == null ? shadersDir : program.sourceRoot();
            if (program.fragmentSource() != null) {
                sourceFiles.putIfAbsent(relative(sourceRoot, program.fragmentPath()),
                        program.fragmentSource());
            }
            if (program.vertexSource() != null) {
                sourceFiles.putIfAbsent(relative(sourceRoot, program.vertexPath()),
                        program.vertexSource());
            }
        }
        return sourceFiles;
    }

    /** Turns a true override into the plain define and returns the names a false one turns off. */
    private static Set<String> applyToggleOverrides(Map<String, String> overrides) {
        Set<String> disabled = new TreeSet<>();
        for (Map.Entry<String, String> override : overrides.entrySet()) {
            if (override.getValue().equalsIgnoreCase("true")) override.setValue("1");
            else if (override.getValue().equalsIgnoreCase("false")) disabled.add(override.getKey());
        }
        return disabled;
    }

    /** The required features Chimera does not provide, each recorded as a deviation; Iris refuses such a pack. */
    private static Set<String> unsupportedFeatures(Set<String> required, List<String> deviations) {
        Set<String> unsupported = PackFeatureFlags.unprovided(required);
        unsupported.forEach(feature -> deviations.add("REQUIRED_FEATURE_UNSUPPORTED:" + feature));
        return unsupported;
    }

    /**
     * The macros shaders.properties is read with, as Iris preprocesses it: the pack's options and undeclared JVM
     * overrides, then Iris's standard environment with {@code IS_IRIS} and the features Chimera provides.
     */
    private static Map<String, String> mergedConditionMacros(
            Map<String, String> optionMacros,
            Map<String, String> overrides,
            Set<String> disabled
    ) {
        Map<String, String> result = new TreeMap<>(optionMacros);
        result.putAll(overrides);
        result.keySet().removeAll(disabled);
        result.putAll(PackEngineDefines.standard());
        result.put(PackEngineDefines.IS_IRIS, "1");
        result.putAll(PackFeatureFlags.propertyMacros());
        return result;
    }

    private static Map<String, String> normalizeOverrides(
            Map<String, String> source,
            List<String> deviations
    ) {
        Map<String, String> result = new TreeMap<>();
        if (source == null) return result;
        for (Map.Entry<String, String> entry : source.entrySet()) {
            String name = entry.getKey() == null ? "" : entry.getKey().trim();
            String value = entry.getValue() == null ? "" : entry.getValue().trim();
            if (!name.matches("[A-Za-z_]\\w*") || !SAFE_OVERRIDE_VALUE.matcher(value).matches()) {
                if (!name.isBlank()) deviations.add("PACK_OPTION_OVERRIDE_UNSUPPORTED:" + name);
                continue;
            }
            result.put(name, value);
        }
        return result;
    }

    private static Map<String, String> systemOptionOverrides() {
        return PackOptionSources.systemOverrides();
    }

    /**
     * Defines for the shader preprocessor: JVM option overrides, provided optional features and, with colour
     * correction, the colour spaces. Nothing shaders.properties defines reaches a program, as Iris preprocesses that
     * file alone.
     */
    Map<String, String> preprocessorDefines() {
        Map<String, String> result = new TreeMap<>();
        defaults.forEach((name, value) -> {
            Option option = options.get(name);
            if (option != null && "chimera.option".equals(option.source())) {
                result.put(name, value);
            }
        });
        result.putAll(PackFeatureFlags.sourceDefines(optionalFeatures));
        // Iris's ShaderPack adds the colour spaces, in ColorSpace's order, to the shader and id-map defines of a
        // pack that sets supportsColorCorrection; currentColorSpace serves the setting
        if (supportsColorCorrection()) {
            result.putAll(COLOR_SPACES);
        }
        return stageIndependentDefaults(result);
    }

    private static final Map<String, String> COLOR_SPACES = Map.of("COLOR_SPACE_SRGB", "0",
            "COLOR_SPACE_DCI_P3", "1", "COLOR_SPACE_DISPLAY_P3", "2", "COLOR_SPACE_REC2020", "3",
            "COLOR_SPACE_ADOBE_RGB", "4");

    /**
     * Drops pack textures whose file is missing, as Iris's ShaderPack.readTexture skips one it cannot read. A raw
     * texture stays declared and refuses its program, since Iris would leave a 1D or 3D sampler reading a 2D image
     * on unit 0; an unsafe path stays declared too.
     */
    private static void dropMissingTextures(Map<String, PackResourceDeclaration> declarations, Path shadersDir,
                                            List<String> deviations) {
        if (shadersDir == null) return;
        declarations.values().removeIf(declaration -> {
            if (declaration.kind() != PackResourceKind.PACK_TEXTURE && declaration.kind() != PackResourceKind.NOISE) {
                return false;
            }
            String source = declaration.source();
            if (PackResourcePlan.isUnsafePath(source) || PackResourcePlan.isNamespacedSource(source)
                    || PackResourcePlan.isHostBlockAtlasSource(source)
                    || PackResourcePlan.resolvePath(shadersDir, source) != null) {
                return false;
            }
            deviations.add("PACK_TEXTURE_DROPPED:" + declaration.key());
            return true;
        });
    }

    /** shaders.properties' supportsColorCorrection, which Iris reads as true or 1. */
    boolean supportsColorCorrection() {
        String value = propertyValues.get("supportsColorCorrection");
        return value != null && (value.trim().equals("true") || value.trim().equals("1"));
    }

    /**
     * Defines a prepared source keeps as {@code #define} lines: the overridden options, and the colour spaces, which
     * packs also read as values.
     */
    Set<String> lockedDefineNames() {
        Set<String> names = new TreeSet<>(overriddenNames());
        if (supportsColorCorrection()) {
            names.addAll(COLOR_SPACES.keySet());
        }
        return Collections.unmodifiableSet(names);
    }

    /** Option names set by a {@code chimera.option.*} JVM property. */
    Set<String> overriddenNames() {
        return options.entrySet().stream()
                .filter(entry -> "chimera.option".equals(entry.getValue().source()))
                .map(Map.Entry::getKey)
                .collect(Collectors.toUnmodifiableSet());
    }

    boolean enabled(String name) {
        return programEnabled.getOrDefault(name, true);
    }

    /** Whether tessellation stages are read; Iris's ProgramSet reads them when the pack lists TESSELLATION_SHADERS. */
    boolean readsTessellation() {
        return hasFeature(PackFeatureFlags.TESSELLATION_SHADERS);
    }

    /** Whether the pack lists the flag as required or optional, as Iris's ShaderPack.hasFeature checks. */
    boolean hasFeature(String flag) {
        return PackFeatureFlags.active(requiredFeatures, optionalFeatures, flag);
    }

    /**
     * Iris matches a switch to the program's path exactly: {@code program.world0/composite2.enabled} names the
     * dimension folder's program, and a bare {@code program.composite2} only the root one.
     */
    boolean enabled(String folder, String name) {
        return enabled(folder == null || folder.isBlank() ? name : folder + "/" + name);
    }

    String snapshotJson() {
        JsonObject root = new JsonObject();
        root.add("options", optionsJson());
        root.add("defaults", stringMap(defaults));
        JsonObject profileJson = new JsonObject();
        profiles.forEach((name, profile) -> profileJson.addProperty(name, profile.expression()));
        root.add("profiles", profileJson);
        root.add("propertyValues", stringMap(propertyValues));
        JsonObject enabledJson = new JsonObject();
        programEnabled.forEach(enabledJson::addProperty);
        root.add("programEnabled", enabledJson);
        root.add("requiredFeatures", strings(requiredFeatures));
        root.add("optionalFeatures", strings(optionalFeatures));
        root.add("unsupportedRequiredFeatures", strings(unsupportedRequiredFeatures));
        root.add("deviations", strings(deviations));
        root.addProperty("activeProfile", activeProfile);
        root.addProperty("runtimeSettings", runtimeSettingsFingerprint());
        if (!resourceDeclarations.isEmpty()) {
            root.addProperty("resourceFingerprint", resourceFingerprint());
        }
        if (!colorwheel.values().isEmpty()) {
            root.add("colorwheel", stringMap(colorwheel.values()));
        }
        return JSON.toJson(root);
    }

    public PackRuntimeSettings runtimeSettings() {
        return runtimeSettings;
    }

    private String runtimeSettingsFingerprint() {
        StringBuilder value = new StringBuilder();
        runtimeSettings.customDescriptors().keySet().stream().sorted()
                .forEach(name -> value.append(name).append(';'));
        return ConformanceReport.sha256(value.toString().getBytes(StandardCharsets.UTF_8));
    }

    String fingerprint() {
        return ConformanceReport.sha256(snapshotJson().getBytes(StandardCharsets.UTF_8));
    }

    List<String> resourceDeviations() {
        return resourceDeclarations.values().stream()
                .map(value -> "PACK_TEXTURE_DECLARED:" + value.key())
                .sorted().toList();
    }

    /** The resolved live sampler slots, or a slot for every declared sampler before resolution. */
    Map<String, Integer> customSamplerSlots() {
        if (samplerSlotsFinalized) {
            return samplerSlots;
        }
        return defaultSamplerSlots();
    }

    /** Slots for the custom samplers the prepared sources read. */
    Map<String, Integer> customSamplerSlots(Set<String> liveSamplers) {
        Map<String, Integer> slots = new TreeMap<>();
        Set<Integer> reserved = reservedTargetSlots(liveSamplers);
        List<Integer> available = SelectorNamespace.PACK_SELECTOR_SLOTS.stream()
                .filter(slot -> !reserved.contains(slot)).toList();
        int next = 0;
        // image samplers take slots first, so a decorative texture cannot starve an image passes write and read;
        // within each group the property key orders the slots
        for (Map.Entry<String, String> entry : propertyValues.entrySet()) {
            String sampler = imageSlotKey(entry);
            if (sampler == null) {
                continue;
            }
            String image = entry.getKey().substring("image.".length());
            if (slots.containsKey(sampler) || UniformRegistry.NAME_TO_SLOT.containsKey(sampler)
                    || liveSamplers == null
                    || (!liveSamplers.contains(sampler) && !liveSamplers.contains(image))) {
                continue;
            }
            if (next < available.size()) {
                slots.put(sampler, available.get(next++));
            }
        }
        for (PackResourceDeclaration declaration : resourceDeclarations.values().stream()
                .sorted(Comparator.comparing(PackResourceDeclaration::key)).toList()) {
            if (declaration.sampler().isBlank() || slots.containsKey(declaration.sampler())
                    || liveSamplers == null || !liveSamplers.contains(declaration.sampler())) {
                continue;
            }
            if (next < available.size()) {
                slots.put(declaration.sampler(), available.get(next++));
            }
        }
        return Collections.unmodifiableMap(slots);
    }

    /** The selector slots of the live colortex samplers, which no custom sampler may take. */
    private static Set<Integer> reservedTargetSlots(Set<String> liveSamplers) {
        Set<Integer> reserved = new TreeSet<>();
        if (liveSamplers == null) {
            return reserved;
        }
        for (String sampler : liveSamplers) {
            Integer target = PackResourcePlan.targetIndex(sampler);
            if (target != null && target <= PostTargetPlan.MAX_TARGET) {
                int slot = SelectorNamespace.colorTargetSlot(target);
                if (slot >= 0) reserved.add(slot);
            }
        }
        return reserved;
    }

    /** The slot key of an {@code image.<name>} entry (AdvancedImageDeclarations.slotKey), or null for any other. */
    private static String imageSlotKey(Map.Entry<String, String> entry) {
        if (!entry.getKey().startsWith("image.")) {
            return null;
        }
        String[] values = AdvancedImageDeclarations.values(entry.getValue());
        if (values.length == 0 || !values[0].matches("[A-Za-z_]\\w*")) {
            return null;
        }
        return AdvancedImageDeclarations.slotKey(entry.getKey().substring("image.".length()), values[0]);
    }

    private Map<String, Integer> defaultSamplerSlots() {
        Map<String, Integer> slots = new TreeMap<>();
        int next = 0;
        for (PackResourceDeclaration declaration : resourceDeclarations.values().stream()
                .sorted(Comparator.comparing(PackResourceDeclaration::key)).toList()) {
            if (declaration.sampler().isBlank() || slots.containsKey(declaration.sampler())) continue;
            if (next < SelectorNamespace.PACK_SELECTOR_SLOTS.size()) {
                slots.put(declaration.sampler(), SelectorNamespace.PACK_SELECTOR_SLOTS.get(next++));
            }
        }
        for (Map.Entry<String, String> entry : propertyValues.entrySet()) {
            String sampler = imageSlotKey(entry);
            if (sampler == null) continue;
            if (slots.containsKey(sampler) || UniformRegistry.NAME_TO_SLOT.containsKey(sampler)) continue;
            if (next < SelectorNamespace.PACK_SELECTOR_SLOTS.size()) {
                slots.put(sampler, SelectorNamespace.PACK_SELECTOR_SLOTS.get(next++));
            }
        }
        return Collections.unmodifiableMap(slots);
    }

    PackSettingsPlan withSamplerSlots(Map<String, Integer> resolved) {
        return new PackSettingsPlan(options, defaults, profiles, propertyValues, programEnabled,
                requiredFeatures, optionalFeatures, unsupportedRequiredFeatures, deviations,
                activeProfile, runtimeSettings, resourceDeclarations,
                resolved == null ? Map.of() : resolved, true, propertyMacros, particleDirectives, colorwheel);
    }

    private String resourceFingerprint() {
        StringBuilder value = new StringBuilder();
        resourceDeclarations.values().stream()
                .sorted(Comparator.comparing(PackResourceDeclaration::key))
                .forEach(declaration -> value.append(declaration.key()).append('|')
                        .append(declaration.stage()).append('|')
                        .append(declaration.sampler()).append('|')
                        .append(declaration.source()).append('\n'));
        return ConformanceReport.sha256(value.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void collectSourceOptions(
            String source,
            String file,
            Map<String, Option> options,
            Map<String, String> defaults,
            List<String> deviations
    ) {
        if (source == null) {
            return;
        }
        for (String line : source.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1)) {
            Matcher active = DEFINE.matcher(line);
            Matcher commented = COMMENTED_DEFINE.matcher(line);
            if (active.matches() || commented.matches()) {
                Matcher match = active.matches() ? active : commented;
                String name = match.group(1);
                if (name.matches("DRAWBUFFERS\\d+") || name.matches("RENDERTARGETS\\d+")) {
                    continue;
                }
                if (isStageContextMacro(name) || isDimensionContextMacro(name)) {
                    continue;
                }
                String value = match.group(2) == null || match.group(2).isBlank()
                        ? "1" : stripComment(match.group(2)).trim();
                List<String> values = valuesFrom(line);
                options.putIfAbsent(name, new Option(name, "define",
                        active.matches() ? value : "0", values, file));
                if (active.matches()) {
                    putDefault(name, value, defaults, deviations);
                }
                continue;
            }
            Matcher constant = CONST.matcher(line);
            if (constant.matches()) {
                String name = constant.group(2);
                String value = stripComment(constant.group(3)).trim();
                options.putIfAbsent(name, new Option(name, constant.group(1), value,
                        valuesFrom(constant.group(4)), file));
                putDefault(name, value, defaults, deviations);
            }
        }
    }

    private static void putDefault(
            String name,
            String value,
            Map<String, String> defaults,
            List<String> deviations
    ) {
        String previous = defaults.putIfAbsent(name, value);
        if (previous != null && !previous.equals(value)) {
            deviations.add("OPTION_CONFLICT:" + name);
        }
    }

    static List<String> valuesFrom(String line) {
        Matcher matcher = OPTION_VALUES.matcher(line == null ? "" : line);
        if (!matcher.find()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (String value : matcher.group(1).split("[\\s,]+")) {
            if (!value.isBlank()) {
                result.add(value);
            }
        }
        return result.stream().distinct().sorted().toList();
    }

    private static String stripComment(String value) {
        int comment = value.indexOf("//");
        return comment < 0 ? value : value.substring(0, comment);
    }

    /** The fullscreen and compute passes among Iris's texture stages, each covering its numbered programs. */
    static final List<String> PASS_TEXTURE_STAGES = List.of(
            "setup", "begin", "shadowcomp", "prepare", "deferred", "composite");

    /** Macros that name the stage or pass being compiled, never a pack-wide option. */
    private static final Set<String> STAGE_CONTEXT_MACROS = Set.of(
            "FSH", "VSH", "GSH", "CSH", "TCS", "TES", "VERTEX_SHADER", "FRAGMENT_SHADER", "GEOMETRY_SHADER",
            "COMPUTE_SHADER", "SHADOW", "COMPOSITE", "DEFERRED", "FINAL", "SETUP");
    private static final Pattern STAGE_CONTEXT_MACRO_FAMILIES = Pattern.compile(
            "COMPOSITE\\d+|DEFERRED\\d+|GBUFFERS_[A-Za-z0-9_]+|DH_[A-Za-z0-9_]+");

    static boolean isStageContextMacro(String name) {
        return STAGE_CONTEXT_MACROS.contains(name) || STAGE_CONTEXT_MACRO_FAMILIES.matcher(name).matches();
    }

    /**
     * A dimension macro a world folder's programs define for themselves, such as OVERWORLD in world0. Like the
     * stage macros, it holds for those files only, so it never becomes a pack-wide default.
     */
    static boolean isDimensionContextMacro(String name) {
        return name.equals("OVERWORLD") || name.equals("NETHER") || name.equals("END");
    }

    static Map<String, String> stageIndependentDefaults(Map<String, String> source) {
        Map<String, String> result = new TreeMap<>();
        if (source != null) {
            source.forEach((name, value) -> {
                if (!isStageContextMacro(name) && !isDimensionContextMacro(name)) {
                    result.put(name, value);
                }
            });
        }
        return Collections.unmodifiableMap(result);
    }

    private static String relative(Path root, Path path) {
        if (path == null) {
            return "";
        }
        if (root == null) {
            return path.getFileName() == null ? "" : path.getFileName().toString().replace('\\', '/');
        }
        try {
            return root.toAbsolutePath().normalize().relativize(path.toAbsolutePath().normalize())
                    .toString().replace('\\', '/');
        } catch (RuntimeException ignored) {
            return path.getFileName() == null ? "" : path.getFileName().toString();
        }
    }

    private JsonArray optionsJson() {
        JsonArray result = new JsonArray();
        options.values().stream().sorted(Comparator.comparing(Option::name)).forEach(option -> {
            JsonObject value = new JsonObject();
            value.addProperty("name", option.name());
            value.addProperty("type", option.type());
            value.addProperty("defaultValue", option.defaultValue());
            value.add("values", strings(option.values()));
            value.addProperty("source", option.source());
            result.add(value);
        });
        return result;
    }

    private static JsonObject stringMap(Map<String, String> values) {
        JsonObject result = new JsonObject();
        new TreeMap<>(values).forEach(result::addProperty);
        return result;
    }

    private static JsonArray strings(Iterable<String> values) {
        JsonArray result = new JsonArray();
        TreeSet<String> sorted = new TreeSet<>();
        for (String value : values) {
            if (value != null) {
                sorted.add(value);
            }
        }
        sorted.forEach(result::add);
        return result;
    }

    private static Map<String, Option> immutableOptions(Map<String, Option> values) {
        return values == null ? Map.of() : Collections.unmodifiableMap(new TreeMap<>(values));
    }

    private static Map<String, Profile> immutableProfiles(Map<String, Profile> values) {
        return values == null ? Map.of() : Collections.unmodifiableMap(new TreeMap<>(values));
    }

    private static Map<String, String> immutableMap(Map<String, String> values) {
        return values == null ? Map.of() : Collections.unmodifiableMap(new TreeMap<>(values));
    }

    private static Set<String> immutableSet(Set<String> values) {
        return values == null ? Set.of() : Collections.unmodifiableSet(new TreeSet<>(values));
    }

    record Option(String name, String type, String defaultValue, List<String> values, String source) {
        Option {
            values = values == null ? List.of() : values.stream().distinct().sorted().toList();
            source = source == null ? "" : source;
        }
    }

    record Profile(String name, String expression) {
        Profile {
            expression = expression == null ? "" : expression.trim();
        }
    }
}
