// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.chimera.render.PackFailureNotices;
import net.chimera.render.PackStorageBufferOwner;
import net.chimera.render.shader.HostPipelineLayout;
import net.chimera.render.shader.MrtPipelineContext;
import net.chimera.render.shader.PackUniformProvider;
import net.chimera.render.vertex.ChimeraVertexFormats;
import net.chimera.shaderpack.PackAdvancedResourcePlan.ProgramBindingLayout;
import net.vulkanmod.render.vertex.CustomVertexFormat;
import net.vulkanmod.vulkan.device.DeviceManager;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_FRAGMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT;

/**
 * Builds GraphicsPipelines from pack programs, samplers taking the bindings after the uniform blocks in slot order.
 * A failed build returns null and the program falls back, except a typed PreparationFailure from anything but
 * shader compilation, which aborts the install.
 */
public final class PackPipelines {
    private static final Pattern USED_DEPTH = Pattern.compile("(?<!\\bfloat\\s{1,9})\\bgl_FragDepth\\b");
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    /** An image declaration's qualifiers, with a layout among them in any order, as GLSL 4.20 allows. */
    static final String IMAGE_QUALIFIERS =
            "(?:layout\\s*\\([^)]*\\)\\s*|(?:uniform|writeonly|readonly|coherent|volatile|restrict)\\s+)*";
    /** A sampler declaration's {@code uniform}, with a layout before or after it. */
    static final String UNIFORM_QUALIFIERS = "(?:layout\\s*\\([^)]*\\)\\s*)?uniform\\s+(?:layout\\s*\\([^)]*\\)\\s*)?";
    static final Pattern STORAGE_IMAGE_DECLARATION = Pattern.compile(
            "(?m)^[ \\t]*" + IMAGE_QUALIFIERS
                    + "(u?i?image(?:1D|2D|3D)(?:Array)?)\\s+([A-Za-z_]\\w*)\\s*;");
    static final Pattern STORAGE_SAMPLER_DECLARATION = Pattern.compile(
            "(?m)^[ \\t]*" + UNIFORM_QUALIFIERS
                    + "([iu]?sampler(?:1D|2D|3D))\\s+([A-Za-z_]\\w*)\\s*;");

    private PackPipelines() {}

    private static OrdinaryDescriptorContract ordinaryContract(
            PackProgramPlan plan, PackAdvancedResourcePlan resources) {
        OrdinaryDescriptorContract contract = resources == null ? null : resources.ordinaryContract(plan.name());
        return contract != null ? contract : PackDescriptorContracts.ordinaryDescriptorContract(plan, Set.of());
    }

    /** A program's bound stage sources and descriptors, with the bound stages it runs between vertex and fragment. */
    record PreparedPipeline(OrdinaryDescriptorContract ordinary, String vertex, BetweenStages between,
            String fragment, ProgramBindingLayout layout, ProgramImageBindingManifest imageBindings) {
        /** The bound geometry stage; null without one. */
        String geometry() {
            return between.geometry();
        }
    }

    static PreparedPipeline prepareShadow(PackProgramPlan plan, PackAdvancedResourcePlan resources) {
        return prepare(plan, resources, UniformRegistry.Stage.SHADOW, plan.convertedVertex());
    }

    static PreparedPipeline preparePost(PackProgramPlan plan, PackAdvancedResourcePlan resources) {
        return prepare(plan, resources, UniformRegistry.Stage.POST, plan.convertedVertex());
    }

    /** Binds the sources and descriptors without a native pipeline, so headless tests check the runtime's contract. */
    static PreparedPipeline prepare(PackProgramPlan plan, PackAdvancedResourcePlan resources,
            UniformRegistry.Stage stage, String vertex) {
        return prepare(plan, resources, stage, vertex, plan.convertedFragment());
    }

    /** The same preparation for a layout variant, whose fragment can differ from the plan's. */
    static PreparedPipeline prepare(PackProgramPlan plan, PackAdvancedResourcePlan resources,
            UniformRegistry.Stage stage, String vertex, String fragment) {
        if (plan.interfacePlan() == null || vertex == null || fragment == null) {
            throw new PreparationFailure("source-projection", "STAGE_SOURCE_MISSING");
        }
        OrdinaryDescriptorContract ordinary = ordinaryContract(plan, resources);
        ProgramBindingLayout layout = resources.bindingLayout(plan.name());
        return new PreparedPipeline(ordinary,
                PackDescriptorContracts.bindPackShader(vertex, plan.name(), resources, layout,
                        plan.interfacePlan().project("vertex", stage), stage, VK_SHADER_STAGE_VERTEX_BIT),
                bindBetween(plan, plan.betweenStages(), resources, layout, plan.interfacePlan(), stage),
                PackDescriptorContracts.bindPackShader(fragment, plan.name(), resources, layout,
                        plan.interfacePlan().project("fragment", stage), stage, VK_SHADER_STAGE_FRAGMENT_BIT), layout,
                ProgramImageBindingManifest.from(layout, ordinary));
    }

    /** Each stage {@code between} the vertex and fragment stages bound as the plan's interface projects it. */
    private static BetweenStages bindBetween(PackProgramPlan plan, BetweenStages between,
            PackAdvancedResourcePlan resources, ProgramBindingLayout layout,
            UniformRegistry.ProgramInterfacePlan interfacePlan, UniformRegistry.Stage stage) {
        return between.map(each -> PackDescriptorContracts.bindPackShader(each.source(), plan.name(), resources,
                layout, interfacePlan.project(each.name(), stage), stage, each.stageBit()));
    }

    /** A prepared program's descriptor set, checked against its shaders and plans before any native object exists. */
    static PackDescriptorLayout prepareLayout(PreparedPipeline prepared, String program,
            PackAdvancedResourcePlan resources) {
        validateSelectorLayout(prepared.layout());
        PackDescriptorLayout layout = PackDescriptorContracts.withAdvancedDescriptors(
                prepared.ordinary().layout(), program, resources);
        String mismatch = PackAdvancedResourcePlan.layoutMismatch(prepared.layout(),
                prepared.vertex(), prepared.between(), prepared.fragment(), layout.descriptorBindings());
        if (mismatch != null) throw new PreparationFailure("descriptor-contract", mismatch);
        prepared.imageBindings().verify(layout.descriptorBindings());
        return layout;
    }

    static void validateSelectorLayout(ProgramBindingLayout layout) {
        if (layout == null) throw new PreparationFailure("descriptor-contract", "DESCRIPTOR_LAYOUT_MISSING");
        for (var descriptor : layout.ordinaryDescriptors()) {
            if (!descriptor.identity().startsWith("resource:")) continue;
            int end = descriptor.identity().indexOf(':', "resource:".length());
            requireSelector(Integer.parseInt(descriptor.identity().substring("resource:".length(), end)));
        }
        for (var image : layout.storageImages()) requireSelector(image.selectorSlot());
        for (var sampler : layout.advancedSamplers()) requireSelector(sampler.selectorSlot());
    }

    static void requireSelector(int slot) {
        if (!SelectorNamespace.isAddressable(slot)) {
            throw new PreparationFailure("descriptor-contract", "SELECTOR_SLOT_UNSUPPORTED:" + slot);
        }
    }

    static final class PreparationFailure extends RuntimeException {
        final String phase;
        final String reason;
        PreparationFailure(String phase, String reason) { this(phase, reason, null); }
        PreparationFailure(String phase, String reason, Throwable cause) {
            super(reason, cause);
            this.phase = phase;
            this.reason = reason;
        }
    }

    /** Compiles a pack program's stages and creates its pipeline; pack uniforms come from the frame state. */
    static GraphicsPipeline createNative(String name, VertexFormat format, PackDescriptorLayout layout,
            String vertex, String fragment, ProgramImageBindingManifest imageBindings) {
        return createNative(name, format, layout, vertex, BetweenStages.NONE, fragment, imageBindings);
    }

    /** The same with the stages {@code between} the vertex and fragment stages. */
    static GraphicsPipeline createNative(String name, VertexFormat format, PackDescriptorLayout layout,
            String vertex, BetweenStages between, String fragment, ProgramImageBindingManifest imageBindings) {
        imageBindings.verify(layout.descriptorBindings());
        return compileNative(name, format, layout, vertex, between, fragment).get();
    }

    /** {@link #createNative} in two steps: the stages compile here, on any thread, and the render thread creates. */
    private static Supplier<GraphicsPipeline> compileNative(String name, VertexFormat format,
            PackDescriptorLayout layout, String vertex, BetweenStages between, String fragment) {
        Supplier<GraphicsPipeline> compiled = typed(() -> HostPipelineLayout.compile(name, format, layout, vertex,
                between, fragment, PackUniformProvider.shared()::supplier, true));
        return () -> typed(compiled);
    }

    /** What {@code step} gives, its failure typed by the phase it belongs to. */
    private static <T> T typed(Supplier<T> step) {
        try {
            return step.get();
        } catch (HostPipelineLayout.LayoutFailure failure) {
            throw new PreparationFailure("descriptor-contract", "BUILDER_CONFIG_REJECTED", failure);
        } catch (HostPipelineLayout.ShaderCompilationFailure failure) {
            throw new PreparationFailure("shader-compilation", "SHADER_COMPILATION_FAILED", failure);
        } catch (RuntimeException failure) {
            throw new PreparationFailure("native-create", "NATIVE_PIPELINE_CREATION_FAILED", failure);
        }
    }

    /** Logs and records a failed build so the program falls back; a typed non-compile failure is rethrown. */
    static void handleBuildFailure(String program, Exception failure) {
        handleBuildFailure(program, program, failure);
    }

    /**
     * The same for one of {@code program}'s pipelines, named {@code pipeline} in the log. The notice names the
     * program, so the load's skip of it is the same failure, told once.
     */
    static void handleBuildFailure(String program, String pipeline, Exception failure) {
        if (failure instanceof PreparationFailure typed
                && !(typed.phase.equals("shader-compilation") && typed.reason.equals("SHADER_COMPILATION_FAILED"))) {
            throw typed;
        }
        recordBuildFailure(program, pipeline, failure);
    }

    /** The same without the rethrow, for a program the pack can do without. */
    static void recordBuildFailure(String program, String pipeline, Exception failure) {
        String phase = failure instanceof PreparationFailure typed ? typed.phase : "source-projection";
        String reason = failure instanceof PreparationFailure typed ? typed.reason
                : failure.getMessage() == null || failure.getMessage().isBlank()
                ? "UNEXPECTED_BUILD_FAILURE" : failure.getMessage();
        Throwable cause = failure.getCause() == null ? failure : failure.getCause();
        HostPipelineLayout.ShaderCompilationFailure compile =
                cause instanceof HostPipelineLayout.ShaderCompilationFailure shaderc ? shaderc : null;
        // one line in latest.log; the stack trace goes to debug.log, the detail to Copy Info and the report
        LOGGER.warn("[chimera] {} skipped: {}", pipeline,
                compile == null ? phase + " failed (" + reason + ")" : errorSummary(compile.getMessage()));
        LOGGER.debug("[chimera] {} build failure", pipeline, cause);
        String pack = PackFailureNotices.currentPack();
        String detail = compile == null ? cause.toString() : CompileErrorLocation.describe(compile.getMessage(),
                compile.source(), PackFailureNotices.currentShadersDir());
        PackFailureNotices.record(new PackFailureNotices.Failure(pack, program, phase,
                PackFailureNotices.Outcome.SKIPPED, compile == null ? reason : compileError(compile.getMessage()),
                "Chimera skipped " + program + (pipeline.equals(program) ? "" : " (" + pipeline + ")") + " in "
                        + pack + ": " + phase + " failed" + (compile == null ? " (" + reason + ")" : "") + ".\n"
                        + detail, cause));
    }

    /** A compiler report's first error, without its file and line; shaderc lists warnings before errors. */
    static String compileError(String report) {
        String first = firstError(report);
        int error = first.indexOf(": error: ");
        return "compile error: " + (error < 0 ? first : first.substring(error + ": error: ".length()));
    }

    /** A compiler report's first error with its file and line, and how many more it has. */
    static String errorSummary(String report) {
        long errors = report == null ? 0 : report.lines().filter(line -> line.contains(": error: ")).count();
        return firstError(report) + (errors > 1 ? " (+" + (errors - 1) + " more)" : "");
    }

    private static String firstError(String report) {
        String text = report == null ? "" : report.strip();
        return text.lines().filter(line -> line.contains(": error: ")).findFirst()
                .orElse(text.lines().findFirst().orElse(""));
    }
    /** A built post pipeline with what its samplers read and the blend its pass draws with. */
    public record PackPost(
            String name,
            GraphicsPipeline pipeline,
            int[] samplerSlots,
            List<String> samplerNames,
            List<String> frameInputs,
            String convertedFragment,
            PostTargetPlan targetPlan,
            ProgramImageBindingManifest imageBindings,
            PackBlendPlan blendPlan
    ) {
        public PackPost {
            Objects.requireNonNull(imageBindings);
            blendPlan = blendPlan == null ? PackBlendPlan.empty() : blendPlan;
            samplerNames = samplerNames == null ? List.of() : List.copyOf(samplerNames);
            frameInputs = frameInputs == null ? List.of() : frameInputs.stream().distinct().sorted().toList();
        }

        /** The colour targets the pass reads from the frame, sampled or stored to, ascending. */
        public List<Integer> requiredColorInputs() {
            List<Integer> inputs = new ArrayList<>(colorInputTargets(frameInputs));
            inputs.addAll(storageTargets());
            return inputs.stream().distinct().sorted().toList();
        }

        /** The colour targets the pass stores to as colorimgN (TargetImages), ascending. */
        public List<Integer> storageTargets() {
            return imageBindings.entries().stream()
                    .filter(entry -> entry.kind() == ProgramImageBindingManifest.Kind.TARGET_IMAGE)
                    .map(entry -> PackResourcePlan.targetIndex(entry.resourceKey())).distinct().sorted().toList();
        }
    }

    /** A built pipeline whose authored output route may leave the host attachment [0]. */
    public interface RoutedPipeline {
        GraphicsPipeline pipeline();

        GeometryOutputPlan outputPlan();

        ProgramImageBindingManifest imageBindings();

        /** True when the authored route differs from the host attachment [0]. */
        default boolean requiresDynamicAttachments() {
            return outputPlan() != null && outputPlan().requiresDynamicAttachments();
        }
    }

    /** One authored program built once per native vertex layout it draws. */
    public interface PipelineVariants {
        Map<VertexFormat, ? extends RoutedPipeline> variants();

        default void cleanUp() { variants().values().forEach(value -> value.pipeline().cleanUp()); }
    }

    /** A built terrain pipeline with its sampler slots. */
    public record PackTerrain(
            GraphicsPipeline pipeline,
            int[] samplerSlots,
            String convertedFragment,
            GeometryOutputPlan outputPlan,
            ProgramImageBindingManifest imageBindings,
            Supplier<TerrainDepth> depth
    ) implements RoutedPipeline {
        public PackTerrain { Objects.requireNonNull(imageBindings); }
    }

    /**
     * What creates the pipeline for a terrain program's depth alone, or else why it can't be drawn apart.
     * {@code identity} differs where either pipeline would.
     */
    public record TerrainDepth(Supplier<GraphicsPipeline> pipeline, String identity, String refusal) {}

    /** A built shadow pipeline with its sampler slots. */
    public record PackShadow(GraphicsPipeline pipeline, int[] samplerSlots, String convertedFragment,
            ProgramImageBindingManifest imageBindings) implements RoutedPipeline {
        public PackShadow { Objects.requireNonNull(imageBindings); }

        /** None: the shadow map's attachments are the shadow pass's own. */
        @Override
        public GeometryOutputPlan outputPlan() {
            return null;
        }
    }

    /**
     * A built entity-family pipeline with its sampler slots.
     *
     * @param readsTangent whether it draws a family format and its program reads at_tangent
     */
    public record PackEntity(
            GraphicsPipeline pipeline,
            int[] samplerSlots,
            String convertedVertex,
            String convertedFragment,
            GeometryOutputPlan outputPlan,
            ProgramImageBindingManifest imageBindings,
            boolean readsTangent
    ) implements RoutedPipeline {
        public PackEntity { Objects.requireNonNull(imageBindings); }
    }

    /** One authored hand program owns a pipeline for each native hand mesh shape. */
    public record PackHand(Map<VertexFormat, PackEntity> variants) implements PipelineVariants {
        public PackHand { variants = Collections.unmodifiableMap(new LinkedHashMap<>(variants)); }
        public PackEntity primary() { return variants.get(DefaultVertexFormat.NEW_ENTITY); }
        /** The variant for a native hand mesh shape, or null for any other layout (glint keeps its host draw). */
        public PackEntity forFormat(VertexFormat format) {
            VertexFormat host = ChimeraVertexFormats.handHostFormat(format);
            return host == null ? null : variants.get(host);
        }
    }

    /**
     * A built particle or host-layout pipeline with its sampler slots.
     *
     * @param readsTangent whether it draws a family format and its program reads at_tangent
     */
    public record PackParticle(
            GraphicsPipeline pipeline,
            int[] samplerSlots,
            String convertedVertex,
            String convertedFragment,
            GeometryOutputPlan outputPlan,
            ProgramImageBindingManifest imageBindings,
            boolean readsTangent
    ) implements RoutedPipeline {
        public PackParticle { Objects.requireNonNull(imageBindings); }
    }

    /** A sky or cloud pipeline that inherits the host pass state. */
    public record PackSky(
            GraphicsPipeline pipeline,
            int[] samplerSlots,
            String convertedVertex,
            String convertedFragment,
            VertexFormat vertexFormat,
            GeometryOutputPlan outputPlan,
            ProgramImageBindingManifest imageBindings
    ) implements RoutedPipeline {
        public PackSky { Objects.requireNonNull(imageBindings); }
    }

    public record PackSkyFamily(Map<VertexFormat, PackSky> variants) implements PipelineVariants {
        public PackSkyFamily { variants = Collections.unmodifiableMap(new LinkedHashMap<>(variants)); }
        public PackSky forFormat(VertexFormat format) { return variants.get(format); }
    }

    public static PackSkyFamily buildSky(
            PackProgramPlan plan, PackAdvancedResourcePlan advancedResources, PackStorageBufferOwner storageOwner
    ) {
        if (plan == null || !plan.executable()) return null;
        Map<VertexFormat, PackSky> variants = new LinkedHashMap<>();
        boolean complete = false;
        try {
            for (var contract : HostLayoutVertexBridge.SKY_CONTRACTS) {
                PackSky sky = buildSkyLike(plan, UniformRegistry.Stage.SKY, skyVertexFormat(contract),
                        "pack_" + plan.name() + "_" + variants.size(), advancedResources, storageOwner,
                        HostLayoutVertexBridge.skyVertexForContract(plan.convertedVertex(), contract));
                if (sky == null) return null;
                variants.put(sky.vertexFormat(), sky);
            }
            complete = true;
            return new PackSkyFamily(variants);
        } finally {
            if (!complete) variants.values().forEach(value -> value.pipeline().cleanUp());
        }
    }

    /** The cloud program over vanilla's cloud mesh. */
    public static PackSky buildCloud(
            PackProgramPlan plan, PackAdvancedResourcePlan advancedResources, PackStorageBufferOwner storageOwner
    ) {
        return buildSkyLike(plan, UniformRegistry.Stage.CLOUD,
                DefaultVertexFormat.POSITION_TEX_COLOR_NORMAL,
                "pack_" + (plan == null ? "clouds" : plan.name()), advancedResources, storageOwner,
                plan == null ? null : plan.convertedVertex());
    }

    public static VertexFormat skyVertexFormat(FamilyAdapterPlan.VertexContract contract) {
        return switch (contract) {
            case SKY_POSITION -> DefaultVertexFormat.POSITION;
            case SKY_POSITION_COLOR -> DefaultVertexFormat.POSITION_COLOR;
            case SKY_POSITION_UV -> DefaultVertexFormat.POSITION_TEX;
            case SKY_POSITION_COLOR_UV ->
                    DefaultVertexFormat.POSITION_TEX_COLOR;
            default -> null;
        };
    }

    private static PackSky buildSkyLike(
            PackProgramPlan plan, UniformRegistry.Stage stage, VertexFormat vertexFormat,
            String pipelineName, PackAdvancedResourcePlan advancedResources, PackStorageBufferOwner storageOwner,
            String convertedVertex
    ) {
        BuiltGeometry built = buildGeometry(plan, stage, pipelineName, vertexFormat, convertedVertex,
                advancedResources, storageOwner);
        return built == null ? null : new PackSky(built.pipeline(), built.samplerSlots(), built.vertexSource(),
                built.fragmentSource(), vertexFormat, built.outputPlan(), built.imageBindings());
    }

    /** What every sky, entity, particle and host-layout pipeline is built into. */
    record BuiltGeometry(
            GraphicsPipeline pipeline,
            int[] samplerSlots,
            String vertexSource,
            String fragmentSource,
            GeometryOutputPlan outputPlan,
            ProgramImageBindingManifest imageBindings,
            boolean readsTangent
    ) {}

    /**
     * Whether a program reads the tangent of the family format it draws. The bridges read a family's tangent only
     * for at_tangent, so a vertex stage that never names it leaves the tangent unread.
     */
    static boolean readsTangent(PackProgramPlan plan, VertexFormat format) {
        if (!ChimeraVertexFormats.isFamilyFormat(format)) return false;
        PreparedShaderSource vertex = plan.stages().get("vertex");
        return vertex == null || vertex.source() == null
                || GlslTokenRewriter.containsIdentifier(vertex.source(), "at_tangent");
    }

    /**
     * A vertex stage built around a program's bound one, and the fragment stage too when the variant runs code
     * there, with the descriptors it adds after the program's own.
     */
    public interface VertexVariant {
        /** The vertex layout the stage reads. */
        VertexFormat format();

        /**
         * {@code boundVertex} has been through {@link #variantInput}; a variant that adds code to the fragment stage
         * passes that through first. {@code firstBinding} is the first descriptor binding left free.
         */
        ObjectMotionOutput.Stages stages(String boundVertex, String boundFragment, int firstBinding);

        PackDescriptorLayout descriptors(PackDescriptorLayout program, int firstBinding);

        /** Whether the build draws depth alone: no colours, no object motion, and no colour target to sample. */
        default boolean depthOnly() {
            return false;
        }

        /** Whether the build writes DLSS's object motion, where the program can. */
        default boolean writesMotion() {
            return !depthOnly();
        }

        /**
         * The variant's {@code plain} stages also writing DLSS's object motion at {@code location}, as Flywheel's
         * instances do unless the variant places its vertices another way.
         */
        default ObjectMotionOutput.Stages withMotion(ObjectMotionOutput.Stages plain,
                                                     List<PackDescriptorLayout.Field> hostFields, int location) {
            return ObjectMotionOutput.addToInstances(plain.vertex(), plain.fragment(), hostFields, location);
        }
    }

    /**
     * A bound stage as a {@link VertexVariant} adds to it: with the device's leniencies and extensions settled,
     * since their passes read a whole stage and do not follow the code a variant adds.
     */
    public static String variantInput(String bound) {
        return GlslVendorExtensions.forVulkan(bound, PackDevice.current());
    }

    /** A program's stages and descriptors as a variant rebuilds them, or as they are without one. */
    private record Rebuilt(String vertex, String fragment, PackDescriptorLayout descriptors) {
        static Rebuilt by(VertexVariant variant, String vertex, String fragment, PackDescriptorLayout descriptors,
                          ProgramImageBindingManifest images) {
            // before the variant's own images, which the manifest does not list
            images.verify(descriptors.descriptorBindings());
            if (variant == null) return new Rebuilt(vertex, fragment, descriptors);
            int firstBinding = descriptors.descriptorBindings().size();
            // the fragment stage stays as bound unless the variant adds code, so it keeps its compiled module
            ObjectMotionOutput.Stages stages = variant.stages(variantInput(vertex), fragment, firstBinding);
            return new Rebuilt(stages.vertex(), stages.fragment(), variant.descriptors(descriptors, firstBinding));
        }
    }

    /**
     * An entity-family program with its vertex stage rebuilt by {@code variant}. The stages compile here, on any
     * thread, and the render thread creates the pipeline from the result; so do the terrain and shadow variants.
     *
     * @throws IllegalStateException when the build fails; the program itself is left as it was
     */
    public static Supplier<PackEntity> compileVertexVariant(
            PackProgramPlan plan, UniformRegistry.Stage stage, String pipelineName, VertexVariant variant,
            PackAdvancedResourcePlan advancedResources, PackStorageBufferOwner storageOwner
    ) {
        if (plan == null || !buildsGeometry(plan, stage, plan.convertedVertex())) {
            throw new IllegalStateException(pipelineName + " has no converted program to build");
        }
        Supplier<BuiltGeometry> compiled = variantStep(pipelineName, () -> compileGeometry(plan, stage, pipelineName,
                variant.format(), plan.convertedVertex(), advancedResources, storageOwner, variant));
        return () -> {
            BuiltGeometry built = variantStep(pipelineName, compiled);
            return new PackEntity(built.pipeline(), built.samplerSlots(), built.vertexSource(),
                    built.fragmentSource(), built.outputPlan(), built.imageBindings(), built.readsTangent());
        };
    }

    /** A variant's failure is its caller's to report, where a program's own is recorded and it falls back. */
    private static <T> T variantStep(String pipelineName, Supplier<T> step) {
        try {
            return step.get();
        } catch (RuntimeException failure) {
            throw new IllegalStateException(pipelineName + " did not build", failure);
        }
    }

    /** Builds one geometry-family pipeline; null when the plan cannot serve {@code stage} or the build fails. */
    static BuiltGeometry buildGeometry(
            PackProgramPlan plan, UniformRegistry.Stage stage, String pipelineName, VertexFormat family,
            String convertedVertex, PackAdvancedResourcePlan advancedResources, PackStorageBufferOwner storageOwner
    ) {
        if (!buildsGeometry(plan, stage, convertedVertex)) return null;
        try {
            return compileGeometry(plan, stage, pipelineName, family, convertedVertex, advancedResources,
                    storageOwner, null).get();
        } catch (Exception e) {
            handleBuildFailure(plan.name(), pipelineName, e);
            return null;
        }
    }

    /**
     * A geometry-family pipeline with its stages compiled. A shadow-lane program draws unblended unless the pack
     * says otherwise, as Iris's shadow programs default to BlendModeOverride.OFF. A {@code variant}, when given,
     * replaces the vertex stage once the program's own stages and descriptors have been checked.
     */
    private static Supplier<BuiltGeometry> compileGeometry(
            PackProgramPlan plan, UniformRegistry.Stage stage, String pipelineName, VertexFormat family,
            String convertedVertex, PackAdvancedResourcePlan advancedResources, PackStorageBufferOwner storageOwner,
            VertexVariant variant
    ) {
        VertexFormat format = drawnFormat(family, stage, plan.familyAdapter().family());
        UniformRegistry.ProgramInterface interfacePlan = plan.interfacePlan().effective(stage);
        int[] declaredSlots = interfacePlan.samplers().stream()
                .mapToInt(UniformRegistry.SamplerBinding::slot).toArray();
        int[] slots = stage.shadowPass() ? shadowSamplerSlots(declaredSlots) : entitySamplerSlots(declaredSlots);
        OrdinaryDescriptorContract ordinary = ordinaryContract(plan, advancedResources);
        advancedResources = advancedResources == null
                ? PackAdvancedResourcePlan.empty() : advancedResources;
        ProgramBindingLayout layout = advancedResources.bindingLayout(plan.name());
        String vertexSource = PackDescriptorContracts.bindPackShader(
                convertedVertex, plan.name(), advancedResources, layout,
                interfacePlan, stage, VK_SHADER_STAGE_VERTEX_BIT);
        PackAdvancedResourcePlan resources = advancedResources;
        BetweenStages between = plan.betweenStages().map(each -> PackDescriptorContracts.bindPackShader(
                EntityVertexBridge.fragmentForFormat(each.source(), format), plan.name(), resources, layout,
                interfacePlan, stage, each.stageBit()));
        String fragmentSource = PackDescriptorContracts.bindPackShader(
                EntityVertexBridge.fragmentForFormat(plan.convertedFragment(), format), plan.name(),
                advancedResources, layout, interfacePlan, stage, VK_SHADER_STAGE_FRAGMENT_BIT);
        if (vertexSource == null || fragmentSource == null) {
            throw new IllegalStateException("advanced " + stage + " image declaration rejected");
        }
        PackDescriptorLayout descriptors = PackDescriptorContracts.withAdvancedDescriptors(ordinary.layout(),
                plan.name(), advancedResources);
        PackDescriptorContracts.verifyAdvancedLayout(descriptors, plan.name(), advancedResources, vertexSource,
                between, fragmentSource, storageOwner);
        ProgramImageBindingManifest imageBindings = ProgramImageBindingManifest.from(layout, ordinary);
        Rebuilt rebuilt = Rebuilt.by(variant, vertexSource, fragmentSource, descriptors, imageBindings);
        boolean motion = variant == null ? takesObjectMotion(plan, stage, format, pipelineName)
                : variant.writesMotion() && takesInstanceMotion(plan, stage, pipelineName);
        GeometryOutputPlan outputPlan = stage.shadowPass() ? null
                : motion ? plan.geometryOutputPlan().withObjectMotion() : plan.geometryOutputPlan();
        int[] attachmentFormats = stage.shadowPass() ? shadowAttachmentFormats(plan)
                : outputPlan != null && outputPlan.requiresDynamicAttachments()
                ? outputPlan.outputFormatsArray() : null;
        PackBlendPlan.Mode[] attachmentBlends = stage.shadowPass()
                ? plan.blendPlan().shadowAttachments(attachmentFormats.length)
                : routedBlends(plan.blendPlan(), outputPlan, attachmentFormats);
        PackBlendPlan.Mode programBlend = blendFuncOverride(plan, stage);
        StageCompiler compiler = (stages, bound) ->
                compileRouted(pipelineName, format, bound, stages.vertex(), between, stages.fragment(),
                        attachmentFormats, attachmentBlends, programBlend);
        ObjectMotionOutput.Stages plain = new ObjectMotionOutput.Stages(rebuilt.vertex(), rebuilt.fragment());
        Compiled compiled = compileStages(plain, rebuilt.descriptors(), variant, format, stage, outputPlan,
                pipelineName, compiler);
        boolean readsTangent = readsTangent(plan, format);
        return () -> new BuiltGeometry(compiled.create(motion, outputPlan), slots, compiled.stages().vertex(),
                compiled.stages().fragment(), outputPlan, imageBindings, readsTangent);
    }

    /**
     * Whether this load's world family programs and Flywheel's parts, even on a terrain lane, draw each vertex's
     * move for DLSS or Frame Generation.
     */
    public static boolean drawsMotion() {
        return ObjectMotionScope.entities();
    }

    /** Whether this load's terrain and water programs may write the motion of what they sway. */
    public static boolean drawsTerrainMotion() {
        return ObjectMotionScope.terrain();
    }

    @FunctionalInterface
    private interface StageCompiler {
        Supplier<GraphicsPipeline> compile(ObjectMotionOutput.Stages stages, PackDescriptorLayout layout);
    }

    private record Compiled(Supplier<GraphicsPipeline> pipeline, ObjectMotionOutput.Stages stages,
                            PackDescriptorLayout layout) {
        /** On the render thread; {@code motion} when the program takes object motion, written or not. */
        GraphicsPipeline create(boolean motion, GeometryOutputPlan output) {
            GraphicsPipeline created = pipeline.get();
            if (motion) MrtPipelineContext.recordObjectMotion(created, output.objectMotionLocation());
            return created;
        }
    }

    /**
     * The stages with DLSS's object motion when {@code output} asks for it: an instanced variant's writer, a
     * terrain program's or a moving thing's. A failed compile retries without the writer, keeping the attachment
     * unwritten so all variants can still draw in the same window.
     */
    private static Compiled compileStages(ObjectMotionOutput.Stages plain, PackDescriptorLayout layout,
            VertexVariant variant, VertexFormat format, UniformRegistry.Stage stage, GeometryOutputPlan output,
            String pipelineName, StageCompiler compiler) {
        if (output == null || !output.objectMotion()) {
            return new Compiled(compiler.compile(plain, layout), plain, layout);
        }
        try {
            int location = output.objectMotionLocation();
            int binding = UniformRegistry.DYNAMIC_TRANSFORMS_BINDING;
            List<PackDescriptorLayout.Field> fields = ObjectMotionOutput.FIELDS;
            ObjectMotionOutput.Stages written;
            if (variant != null) {
                written = variant.withMotion(plain, layout.fields(binding), location);
            } else if (ObjectMotionOutput.appliesToTerrain(stage)) {
                fields = ObjectMotionOutput.TERRAIN_FIELDS;
                written = ObjectMotionOutput.addToTerrain(plain.vertex(), plain.fragment(), layout.fields(binding),
                        location);
            } else {
                written = ObjectMotionOutput.add(plain.vertex(), plain.fragment(), format, location);
            }
            PackDescriptorLayout widened = layout.withFieldsAfter(binding, fields);
            Compiled compiled = new Compiled(compiler.compile(written, widened), written, widened);
            LOGGER.debug("[chimera] object motion on for {}", pipelineName);
            return compiled;
        } catch (RuntimeException failure) {
            LOGGER.warn("[chimera] object motion off for {}: {}", pipelineName, failure.toString());
            LOGGER.debug("[chimera] object motion failure for {}", pipelineName, failure);
            return new Compiled(compiler.compile(plain, layout), plain, layout);
        }
    }

    /** Whether a {@code stage} program drawn on {@code drawn} writes DLSS's object motion; a refusal is logged. */
    private static boolean takesObjectMotion(PackProgramPlan plan, UniformRegistry.Stage stage, VertexFormat drawn,
                                             String pipelineName) {
        return ObjectMotionOutput.applies(stage, drawn)
                && unrefused(ObjectMotionOutput.refusal(plan, attachmentLimit()), pipelineName);
    }

    /** Whether an instanced variant of a {@code stage} program writes DLSS's object motion; a refusal is logged. */
    static boolean takesInstanceMotion(PackProgramPlan plan, UniformRegistry.Stage stage, String name) {
        return drawsMotion() && writesMoves(stage, plan.familyAdapter().family())
                && unrefused(ObjectMotionOutput.refusal(plan, attachmentLimit()), name);
    }

    /** Whether a terrain or water program on {@code vertex} writes DLSS's object motion; a refusal is logged. */
    private static boolean takesTerrainMotion(PackProgramPlan plan, UniformRegistry.Stage stage, String vertex,
                                              String pipelineName) {
        return drawsTerrainMotion() && ObjectMotionOutput.appliesToTerrain(stage)
                && unrefused(ObjectMotionOutput.terrainRefusal(plan, vertex, attachmentLimit()), pipelineName);
    }

    private static boolean unrefused(String refusal, String pipelineName) {
        if (refusal != null) {
            LOGGER.debug("[chimera] object motion off for {}: {}", pipelineName, refusal);
        }
        return refusal == null;
    }

    private static int attachmentLimit() {
        return Math.min(MrtPipelineContext.LOGICAL_LIMIT, deviceMaxColorAttachments());
    }

    /** The format a {@code stage} program of {@code family} draws {@code layout} on: with the move if it writes it. */
    public static VertexFormat drawnFormat(VertexFormat layout, UniformRegistry.Stage stage,
                                           FamilyAdapterPlan.Family family) {
        return ChimeraVertexFormats.family(layout, drawsMotion() && writesMoves(stage, family));
    }

    /**
     * Whether a load writing motion draws a {@code stage} program of {@code family} with each vertex's move: a world
     * draw, but not the first-person hand, which moves with the camera and keeps its motion at zero (CameraMotion).
     * Crumbling and spider eyes write no depth, so no motion; a beacon beam's scrolling UV never matches.
     */
    public static boolean writesMoves(UniformRegistry.Stage stage, FamilyAdapterPlan.Family family) {
        return !stage.shadowPass() && stage != UniformRegistry.Stage.HAND
                && family != FamilyAdapterPlan.Family.SPIDER_EYES && family != FamilyAdapterPlan.Family.DAMAGED_BLOCK
                && family != FamilyAdapterPlan.Family.BEACON_BEAM;
    }

    /** Whether an executable plan has both converted stages, an interface, and a stage to build for. */
    private static boolean buildsGeometry(PackProgramPlan plan, UniformRegistry.Stage stage, String convertedVertex) {
        return plan != null && plan.executable() && plan.convertedVertex() != null && convertedVertex != null
                && plan.convertedFragment() != null && plan.interfacePlan() != null && stage != null;
    }

    /**
     * The blend for a pipeline without an attachment contract, drawing colortex0 in VulkanMod's render pass: the
     * program's directive, as Iris's BlendModeOverride replaces the host blend, or null to keep the host's.
     */
    static PackBlendPlan.Mode[] hostPassBlends(PackBlendPlan blendPlan) {
        return blendPlan == null ? null : blendPlan.attachments(List.of(0));
    }

    /**
     * The blend modes for a world pipeline's attachments: the authored route's when it takes its own
     * attachments, and the host pass's otherwise. The object motion target never blends.
     */
    private static PackBlendPlan.Mode[] routedBlends(PackBlendPlan blendPlan, GeometryOutputPlan outputPlan,
                                                     int[] attachmentFormats) {
        if (attachmentFormats == null) return hostPassBlends(blendPlan);
        PackBlendPlan.Mode[] blends = blendPlan.attachments(outputPlan.targetSlots());
        if (blends == null || !outputPlan.objectMotion()) return blends;
        PackBlendPlan.Mode[] withMotion = Arrays.copyOf(blends, blends.length + 1);
        withMotion[blends.length] = PackBlendPlan.Mode.OFF;
        return withMotion;
    }

    /**
     * Compiles a pipeline to create under its attachment contract, if any, which it keeps for the variants VulkanMod
     * creates lazily. The {@code blend.<program>} directive is registered for its draws' blendFunc.
     */
    private static Supplier<GraphicsPipeline> compileRouted(
            String name, VertexFormat format, PackDescriptorLayout layout, String vertex, BetweenStages between,
            String fragment, int[] attachmentFormats, PackBlendPlan.Mode[] attachmentBlends,
            PackBlendPlan.Mode programBlend
    ) {
        Supplier<GraphicsPipeline> compiled = compileNative(name, format, layout, vertex, between, fragment);
        return () -> createRouted(compiled, attachmentFormats, attachmentBlends, programBlend);
    }

    private static GraphicsPipeline createRouted(Supplier<GraphicsPipeline> compiled, int[] attachmentFormats,
            PackBlendPlan.Mode[] attachmentBlends, PackBlendPlan.Mode programBlend) {
        if (attachmentFormats != null) {
            MrtPipelineContext.begin(attachmentFormats, deviceMaxColorAttachments(), attachmentBlends);
        }
        GraphicsPipeline pipeline;
        try {
            pipeline = compiled.get();
        } finally {
            if (attachmentFormats != null) MrtPipelineContext.end();
        }
        if (attachmentFormats != null) {
            MrtPipelineContext.register(pipeline, attachmentFormats, attachmentBlends);
        } else {
            MrtPipelineContext.registerHostPassBlends(pipeline, attachmentBlends);
        }
        PackUniformProvider.registerProgramBlend(pipeline, programBlend);
        return pipeline;
    }

    /**
     * The blend a program's draws report as blendFunc, or null for the host's. Iris's SodiumShader and its LODs'
     * program apply the directive before the uniforms update, so an off directive reads zero; ExtendedShader reports
     * only an enabled one.
     */
    private static PackBlendPlan.Mode blendFuncOverride(PackProgramPlan plan, UniformRegistry.Stage stage) {
        PackBlendPlan.Mode directive = plan.blendPlan().program();
        if (directive == null) return null;
        boolean sodium = IrisCoreProfile.patchFor(plan.name(), stage, false) == IrisCoreProfile.Patch.SODIUM;
        return sodium || LodProgram.isLod(plan.name()) || directive.enabled() ? directive : null;
    }

    /** Builds a post pipeline with the session's resource and advanced-resource contracts. */
    public static PackPost buildPost(
            PackProgramPlan plan,
            PackResourcePlan resources,
            PackAdvancedResourcePlan advancedResources, PackStorageBufferOwner storageOwner
    ) {
        if (plan == null || !plan.executable() || plan.targetPlan() == null
                || plan.convertedFragment() == null) {
            return null;
        }
        try {
            advancedResources = advancedResources == null
                    ? PackAdvancedResourcePlan.empty() : advancedResources;
            UniformRegistry.ProgramInterface interfacePlan = plan.interfacePlan()
                    .effective(UniformRegistry.Stage.POST);
            int[] slots = interfacePlan.samplers().stream()
                    .mapToInt(UniformRegistry.SamplerBinding::slot)
                    .toArray();
            List<String> samplerNames = interfacePlan.samplers().stream()
                    .map(UniformRegistry.SamplerBinding::name).toList();
            PackResourcePlan frame = resources == null ? PackResourcePlan.empty() : resources;
            List<String> frameInputs = samplerNames.stream().map(name -> frame.frameResource(plan.name(), name))
                    .filter(Objects::nonNull).toList();
            PreparedPipeline prepared = preparePost(plan, advancedResources);
            String vertexSource = prepared.vertex();
            String fragmentSource = prepared.fragment();
            PackDescriptorLayout layout = prepareLayout(prepared, plan.name(), advancedResources);
            PackDescriptorContracts.verifyAdvancedLayout(layout, plan.name(), advancedResources, vertexSource,
                    fragmentSource, storageOwner);
            GraphicsPipeline pipeline = createNative("pack_" + plan.name(), CustomVertexFormat.NONE, layout,
                    vertexSource, fragmentSource, prepared.imageBindings());
            return new PackPost(plan.name(), pipeline, slots, samplerNames, frameInputs,
                    fragmentSource, plan.targetPlan(), prepared.imageBindings(), plan.blendPlan());
        } catch (Exception e) {
            handleBuildFailure(plan.name(), e);
            return null;
        }
    }

    /** Whether a Colorwheel program can draw see-through parts a depth layer at a time (DepthLayers). */
    public static boolean takesDepthLayers(PackProgramPlan plan) {
        return plan.convertedVertex() != null && plan.betweenStages().present().isEmpty()
                && !writesDepth(plan.convertedFragment())
                && ObjectMotionOutput.sparesVaryings(plan.convertedVertex(), ObjectMotionOutput.FLYWHEEL_VARYINGS);
    }

    /** Whether a converted fragment stage may write gl_FragDepth: UnwrittenFragDepth leaves no read of it otherwise. */
    static boolean writesDepth(String fragment) {
        return USED_DEPTH.matcher(GlslLexer.stripComments(fragment)).find();
    }

    /**
     * A terrain or water program with its vertex stage rebuilt by {@code variant}, which reads the converted stage.
     *
     * @throws RuntimeException when the build fails; the program itself is left as it was
     */
    public static Supplier<PackTerrain> compileTerrainVariant(PackProgramPlan plan, VertexVariant variant,
            PackAdvancedResourcePlan advancedResources, PackStorageBufferOwner storageOwner) {
        if (!buildsTerrain(plan)) throw new IllegalStateException("no terrain program to build around");
        String name = "pack_" + plan.name() + "_instanced";
        Supplier<PackTerrain> compiled = variantStep(name, () -> compileTerrainLikePlan(plan, variant.format(),
                advancedResources, storageOwner, variant));
        return () -> variantStep(name, compiled);
    }

    /** Builds the shadow pipeline on the pack-wide terrain format, so its vertices match the terrain builder's. */
    public static PackShadow buildShadow(
            PackProgramPlan plan,
            TerrainMaterialPlan materialPlan,
            PackAdvancedResourcePlan advancedResources, PackStorageBufferOwner storageOwner
    ) {
        if (!buildsTerrain(plan)) return null;
        try {
            return compileShadow(plan, ChimeraVertexFormats.terrainFormat(materialPlan), advancedResources,
                    storageOwner, null).get();
        } catch (Exception e) {
            handleBuildFailure(plan.name(), e);
            return null;
        }
    }

    /**
     * The shadow program with its vertex stage rebuilt by {@code variant}, which reads the converted stage.
     *
     * @throws RuntimeException when the build fails; the program itself is left as it was
     */
    public static Supplier<PackShadow> compileShadowVariant(PackProgramPlan plan, VertexVariant variant,
            PackAdvancedResourcePlan advancedResources, PackStorageBufferOwner storageOwner) {
        if (!buildsTerrain(plan)) throw new IllegalStateException("no shadow program to build around");
        String name = "pack_" + plan.name() + "_instanced";
        Supplier<PackShadow> compiled = variantStep(name, () -> compileShadow(plan, variant.format(),
                advancedResources, storageOwner, variant));
        return () -> variantStep(name, compiled);
    }

    private static Supplier<PackShadow> compileShadow(
            PackProgramPlan plan, VertexFormat format, PackAdvancedResourcePlan advancedResources,
            PackStorageBufferOwner storageOwner, VertexVariant variant
    ) {
        UniformRegistry.ProgramInterface interfacePlan = plan.interfacePlan()
                .effective(UniformRegistry.Stage.SHADOW);
        int[] declaredSlots = interfacePlan.samplers().stream()
                .mapToInt(UniformRegistry.SamplerBinding::slot)
                .toArray();
        int[] slots = shadowSamplerSlots(declaredSlots);
        PreparedPipeline prepared = prepareShadow(plan, advancedResources);
        String vertexSource = prepared.vertex();
        String fragmentSource = prepared.fragment();
        PackDescriptorLayout layout = prepareLayout(prepared, plan.name(), advancedResources);
        PackDescriptorContracts.verifyAdvancedLayout(layout, plan.name(), advancedResources, vertexSource,
                prepared.between(), fragmentSource, storageOwner);
        int[] attachmentFormats = shadowAttachmentFormats(plan);
        Rebuilt rebuilt = Rebuilt.by(variant, vertexSource, fragmentSource, layout, prepared.imageBindings());
        Supplier<GraphicsPipeline> compiled = compileRouted(
                "pack_" + plan.name() + (variant == null ? "" : "_instanced"), format,
                rebuilt.descriptors(), rebuilt.vertex(), prepared.between(), rebuilt.fragment(), attachmentFormats,
                plan.blendPlan().shadowAttachments(attachmentFormats.length,
                        LodProgram.isLod(plan.name()) ? null : PackBlendPlan.Mode.OFF),
                blendFuncOverride(plan, UniformRegistry.Stage.SHADOW));
        return () -> new PackShadow(compiled.get(), slots, rebuilt.fragment(), prepared.imageBindings());
    }

    /** The shadow map's colour attachment formats; without pack settings, Iris's default of two RGBA8 targets. */
    private static int[] shadowAttachmentFormats(PackProgramPlan plan) {
        List<Integer> formats = plan.shadowAttachmentFormats();
        if (formats.isEmpty()) return new int[] {37, 37};
        return formats.stream().mapToInt(Integer::intValue).toArray();
    }

    /**
     * Builds shadow_entities or shadow_block on EXTENDED_ENTITY for the shadow pass's caster lanes, Iris's
     * SHADOW_ENTITIES_CUTOUT and SHADOW_BLOCK.
     */
    public static PackEntity buildShadowEntities(
            PackProgramPlan plan, PackAdvancedResourcePlan advancedResources, PackStorageBufferOwner storageOwner
    ) {
        return plan == null ? null
                : buildEntityLike(plan, UniformRegistry.Stage.SHADOW_ENTITY, "pack_" + plan.name(),
                ChimeraVertexFormats.EXTENDED_ENTITY, advancedResources, storageOwner);
    }

    /** Builds gbuffers_entities on the extended entity format. */
    public static PackEntity buildEntity(
            PackProgramPlan plan, PackAdvancedResourcePlan advancedResources, PackStorageBufferOwner storageOwner
    ) {
        return buildEntityLike(plan, UniformRegistry.Stage.ENTITY, "pack_gbuffers_entities",
                ChimeraVertexFormats.EXTENDED_ENTITY, advancedResources, storageOwner);
    }

    private static boolean buildsTerrain(PackProgramPlan plan) {
        return plan != null && plan.executable() && plan.convertedVertex() != null
                && plan.convertedFragment() != null;
    }

    /** Builds the terrain or water pipeline on the pack-wide terrain format. */
    public static PackTerrain buildTerrain(
            PackProgramPlan plan,
            TerrainMaterialPlan materialPlan,
            PackAdvancedResourcePlan advancedResources, PackStorageBufferOwner storageOwner
    ) {
        if (!buildsTerrain(plan)) return null;
        try {
            return compileTerrainLikePlan(plan, ChimeraVertexFormats.terrainFormat(materialPlan),
                    advancedResources, storageOwner, null).get();
        } catch (Exception e) {
            handleBuildFailure(plan.name(), e);
            return null;
        }
    }

    private static Supplier<PackTerrain> compileTerrainLikePlan(
            PackProgramPlan plan, VertexFormat format,
            PackAdvancedResourcePlan advancedResources, PackStorageBufferOwner storageOwner, VertexVariant variant
    ) {
        UniformRegistry.Stage stage = FamilyAdapterRegistry.laneProgram(plan.name()).equals("gbuffers_water")
                ? UniformRegistry.Stage.TRANSLUCENT : UniformRegistry.Stage.GEOMETRY;
        BoundTerrain terrain = bindTerrain(plan, stage, advancedResources, storageOwner);
        String pipelineName = "pack_" + plan.name() + (variant == null ? "" : "_instanced");
        boolean motion = variant == null ? takesTerrainMotion(plan, stage, terrain.vertex(), pipelineName)
                : variant.writesMotion() && takesInstanceMotion(plan, stage, pipelineName);
        // an authored route takes its own attachments; otherwise the layer draws in the host pass
        GeometryOutputPlan outputPlan = motion ? plan.geometryOutputPlan().withObjectMotion()
                : plan.geometryOutputPlan();
        boolean dynamicAttachments = outputPlan != null && outputPlan.requiresDynamicAttachments();
        int[] attachmentFormats = dynamicAttachments ? outputPlan.outputFormatsArray() : null;
        PackBlendPlan.Mode[] attachmentBlends = routedBlends(plan.blendPlan(), outputPlan, attachmentFormats);
        PackBlendPlan.Mode programBlend = blendFuncOverride(plan, stage);
        StageCompiler compiler = (stages, bound) ->
                compileRouted(pipelineName, format, bound, stages.vertex(), terrain.between(), stages.fragment(),
                        attachmentFormats, attachmentBlends, programBlend);
        Rebuilt rebuilt = Rebuilt.by(variant, terrain.vertex(), terrain.fragment(), terrain.descriptors(),
                terrain.imageBindings());
        PackDescriptorLayout descriptors = rebuilt.descriptors();
        ObjectMotionOutput.Stages plain = new ObjectMotionOutput.Stages(rebuilt.vertex(), rebuilt.fragment());
        Compiled compiled = compileStages(plain, descriptors, variant, format, stage, outputPlan, pipelineName,
                compiler);
        Supplier<TerrainDepth> depth = () -> compileDepth(pipelineName + "_depth", format, compiled,
                terrain.between(), attachmentFormats, attachmentBlends);
        return () -> new PackTerrain(compiled.create(motion, outputPlan), terrain.slots(), terrain.fragment(),
                outputPlan, terrain.imageBindings(), depth);
    }

    private static TerrainDepth compileDepth(String name, VertexFormat format, Compiled compiled,
            BetweenStages between, int[] attachmentFormats, PackBlendPlan.Mode[] attachmentBlends) {
        String vertex = compiled.stages().vertex();
        String whole = compiled.stages().fragment();
        TerrainDepthStage.Compiler compiler = (source, stage) -> HostPipelineLayout.packModule(name, source, stage);
        String fragment;
        try {
            fragment = TerrainDepthStage.of(vertex, whole, between, attachmentBlends, compiler);
        } catch (TerrainDepthStage.Refusal refusal) {
            return new TerrainDepth(null, null, refusal.getMessage());
        }
        return new TerrainDepth(compileRouted(name, format, compiled.layout(), vertex, BetweenStages.NONE, fragment,
                attachmentFormats, null, null),
                TerrainDepthStage.identity(vertex, whole, fragment, attachmentFormats, compiler), null);
    }

    /** A terrain-like program's stages with the pack's descriptors bound. */
    private record BoundTerrain(String vertex, String fragment, BetweenStages between,
                                PackDescriptorLayout descriptors, ProgramImageBindingManifest imageBindings,
                                int[] slots) {
    }

    /** @throws IllegalStateException when the pack's image declarations do not bind */
    private static BoundTerrain bindTerrain(PackProgramPlan plan, UniformRegistry.Stage stage,
                                            PackAdvancedResourcePlan advancedResources,
                                            PackStorageBufferOwner storageOwner) {
        UniformRegistry.ProgramInterface interfacePlan = plan.interfacePlan().effective(stage);
        int[] slots = interleaveLightmap(interfacePlan.samplers().stream()
                .mapToInt(UniformRegistry.SamplerBinding::slot).toArray());
        OrdinaryDescriptorContract ordinary = ordinaryContract(plan, advancedResources);
        ProgramBindingLayout layout = advancedResources.bindingLayout(plan.name());
        if (layout == null) {
            throw new IllegalStateException("advanced terrain image declaration rejected");
        }
        String fragment = PackDescriptorContracts.bindPackShader(plan.convertedFragment(), plan.name(),
                advancedResources, layout, interfacePlan, stage, VK_SHADER_STAGE_FRAGMENT_BIT);
        if (fragment == null) {
            throw new IllegalStateException("advanced terrain image declaration rejected");
        }
        String vertex = PackDescriptorContracts.bindPackShader(plan.convertedVertex(), plan.name(),
                advancedResources, layout, interfacePlan, stage, VK_SHADER_STAGE_VERTEX_BIT);
        if (vertex == null) {
            throw new IllegalStateException("advanced terrain vertex image declaration rejected");
        }
        BetweenStages between = bindBetween(plan, plan.betweenStages(), advancedResources, layout,
                plan.interfacePlan(), stage);
        PackDescriptorLayout descriptors = PackDescriptorContracts.withAdvancedDescriptors(ordinary.layout(),
                plan.name(), advancedResources);
        PackDescriptorContracts.verifyAdvancedLayout(descriptors, plan.name(), advancedResources, vertex, between,
                fragment, storageOwner);
        return new BoundTerrain(vertex, fragment, between, descriptors,
                ProgramImageBindingManifest.from(layout, ordinary), slots);
    }

    private static int deviceMaxColorAttachments() {
        if (DeviceManager.deviceProperties == null) return 8;
        return DeviceManager.deviceProperties.limits().maxColorAttachments();
    }

    /** The declared registry slots behind the atlas and the lightmap, which every terrain program binds first. */
    static int[] interleaveLightmap(int[] slots) {
        int[] withoutLightmap = Arrays.stream(slots)
                .filter(slot -> slot != 2)
                .distinct()
                .toArray();
        boolean hasAtlas = Arrays.stream(withoutLightmap).anyMatch(slot -> slot == 0);
        int[] withAtlas = hasAtlas
                ? withoutLightmap
                : prepend(0, withoutLightmap);
        int[] out = new int[withAtlas.length + 1];
        System.arraycopy(withAtlas, 0, out, 0, 1);
        out[1] = 2;
        System.arraycopy(withAtlas, 1, out, 2, withAtlas.length - 1);
        return out;
    }

    /** The declared slots in order, with the atlas added when a shadow shader samples the lightmap. */
    static int[] shadowSamplerSlots(int[] declaredSlots) {
        boolean hasLightmap = Arrays.stream(declaredSlots).anyMatch(slot -> slot == 2);
        TreeSet<Integer> slots = new TreeSet<>();
        for (int slot : declaredSlots) slots.add(slot);
        if (hasLightmap) slots.add(0);
        return slots.stream().mapToInt(Integer::intValue).toArray();
    }

    /** The declared registry slots in order, as the host entity draw binds them. */
    public static int[] entitySamplerSlots(int[] declaredSlots) {
        return Arrays.stream(declaredSlots).distinct().sorted().toArray();
    }

    /** The colour targets a post pass's frame inputs name, legacy aliases included (gaux3 is 6), ascending. */
    static List<Integer> colorInputTargets(List<String> frameInputs) {
        return frameInputs.stream().map(PackResourcePlan::targetIndex).filter(Objects::nonNull)
                .filter(target -> target <= PostTargetPlan.MAX_TARGET).distinct().sorted().toList();
    }

    private static int[] prepend(int value, int[] values) {
        int[] result = new int[values.length + 1];
        result[0] = value;
        System.arraycopy(values, 0, result, 1, values.length);
        return result;
    }

    /** Builds any entity-family program with its family's stage: block, hand or entity. */
    public static PackEntity buildEntityFamily(
            PackProgramPlan plan, PackAdvancedResourcePlan advancedResources, PackStorageBufferOwner storageOwner
    ) {
        if (plan == null) {
            return null;
        }
        FamilyAdapterPlan.Family family = plan.familyAdapter().family();
        UniformRegistry.Stage stage = switch (family) {
            case BLOCK, BLOCK_TRANSLUCENT -> UniformRegistry.Stage.BLOCK;
            case HAND, HAND_WATER -> UniformRegistry.Stage.HAND;
            default -> UniformRegistry.Stage.ENTITY;
        };
        return buildEntityLike(plan, stage, "pack_" + plan.name(), ChimeraVertexFormats.EXTENDED_ENTITY,
                advancedResources, storageOwner, familyVertex(plan));
    }

    /** The converted vertex a family draws with; spider eyes use Iris's fullbright keys, so read light (240, 240). */
    static String familyVertex(PackProgramPlan plan) {
        String vertex = plan.convertedVertex();
        return vertex != null && plan.familyAdapter().family() == FamilyAdapterPlan.Family.SPIDER_EYES
                ? EntityVertexBridge.fullbrightLight(vertex) : vertex;
    }

    /**
     * gbuffers_damagedblock on the crumbling overlay's BLOCK buffers widened to EXTENDED_BLOCK, as Iris widens
     * every BLOCK buffer to TERRAIN. The overlay draws fullbright, and its entity ids read 0.
     */
    public static PackEntity buildDamagedBlock(
            PackProgramPlan plan, PackAdvancedResourcePlan advancedResources, PackStorageBufferOwner storageOwner
    ) {
        return buildLayoutVariant(plan, DefaultVertexFormat.BLOCK, "crumbling", advancedResources, storageOwner,
                EntityVertexBridge::crumblingInputs);
    }

    /** Builds gbuffers_block on the extended entity format. */
    public static PackEntity buildBlock(
            PackProgramPlan plan, PackAdvancedResourcePlan advancedResources, PackStorageBufferOwner storageOwner
    ) {
        return buildEntityLike(plan, UniformRegistry.Stage.BLOCK, "pack_gbuffers_block",
                ChimeraVertexFormats.EXTENDED_ENTITY, advancedResources, storageOwner);
    }

    /**
     * The same entity or block program built for another native host layout. Iris draws TEXT with
     * IrisVertexFormats.GLYPH through gbuffers_entities_translucent, TEXT_BE through gbuffers_block_translucent
     * (falling back to gbuffers_block), and MOVING_BLOCK with IrisVertexFormats.TERRAIN through gbuffers_block.
     */
    public static PackEntity buildLayoutVariant(
            PackProgramPlan plan, VertexFormat host, String layout,
            PackAdvancedResourcePlan advancedResources, PackStorageBufferOwner storageOwner
    ) {
        return buildLayoutVariant(plan, host, layout, advancedResources, storageOwner, UnaryOperator.identity());
    }

    /** {@link #buildLayoutVariant}, with {@code inputs} rewriting the layout's vertex inputs. */
    private static PackEntity buildLayoutVariant(
            PackProgramPlan plan, VertexFormat host, String layout, PackAdvancedResourcePlan advancedResources,
            PackStorageBufferOwner storageOwner, UnaryOperator<String> inputs
    ) {
        VertexFormat extended = host == null ? null : ChimeraVertexFormats.extendedLayout(host);
        if (plan == null || !plan.executable() || extended == null) return null;
        try {
            String vertex = inputs.apply(EntityVertexBridge.layoutVertexForFormat(plan.convertedVertex(), host));
            return buildEntityLike(plan, plan.familyAdapter().stage(), "pack_" + plan.name() + "_" + layout,
                    extended, advancedResources, storageOwner, vertex);
        } catch (IllegalArgumentException unsupported) {
            return null;
        }
    }

    /** Builds the first-person hand program once per native hand mesh shape. */
    public static PackHand buildHand(
            PackProgramPlan plan, PackAdvancedResourcePlan advancedResources, PackStorageBufferOwner storageOwner
    ) {
        if (plan == null || !plan.executable()) return null;
        Map<VertexFormat, PackEntity> variants = new LinkedHashMap<>();
        boolean complete = false;
        try {
            for (var entry : ChimeraVertexFormats.handFormats().entrySet()) {
                String vertex = EntityVertexBridge.handVertexForFormat(plan.convertedVertex(), entry.getKey());
                PackEntity built = buildEntityLike(plan, UniformRegistry.Stage.HAND,
                        "pack_" + plan.name() + "_" + variants.size(), entry.getValue(),
                        advancedResources, storageOwner, vertex);
                if (built == null) return null;
                variants.put(entry.getKey(), built);
            }
            complete = true;
            return new PackHand(variants);
        } finally {
            if (!complete) variants.values().forEach(value -> value.pipeline().cleanUp());
        }
    }

    static PackEntity buildEntityLike(
            PackProgramPlan plan,
            UniformRegistry.Stage stage,
            String pipelineName,
            VertexFormat vertexFormat,
            PackAdvancedResourcePlan advancedResources, PackStorageBufferOwner storageOwner
    ) {
        return buildEntityLike(plan, stage, pipelineName, vertexFormat, advancedResources, storageOwner,
                plan == null ? null : plan.convertedVertex());
    }

    static PackEntity buildEntityLike(
            PackProgramPlan plan, UniformRegistry.Stage stage, String pipelineName, VertexFormat vertexFormat,
            PackAdvancedResourcePlan advancedResources, PackStorageBufferOwner storageOwner, String convertedVertex
    ) {
        BuiltGeometry built = buildGeometry(plan, stage, pipelineName, vertexFormat,
                convertedVertex,
                advancedResources, storageOwner);
        return built == null ? null
                : new PackEntity(built.pipeline(), built.samplerSlots(), built.vertexSource(),
                built.fragmentSource(), built.outputPlan(), built.imageBindings(), built.readsTangent());
    }

    /** Builds the particle family on the host DefaultVertexFormat.PARTICLE path. */
    public static PackParticle buildParticle(
            PackProgramPlan plan, PackAdvancedResourcePlan advancedResources, PackStorageBufferOwner storageOwner
    ) {
        return buildParticle(plan, "pack_gbuffers_particles", particleFormat(), advancedResources, storageOwner);
    }

    /** Builds an independent particle-family pipeline on {@code format}: translucent particles' or weather's. */
    public static PackParticle buildParticleFamily(
            PackProgramPlan plan, VertexFormat format, PackAdvancedResourcePlan advancedResources,
            PackStorageBufferOwner storageOwner
    ) {
        return plan == null ? null : buildParticle(plan, "pack_" + plan.name(), format, advancedResources,
                storageOwner);
    }

    /**
     * The layout particle programs draw vanilla's sheets on: with each vertex's move for a load writing motion
     * (ChimeraEntityBridge.movingParticles). Weather shares the host layout but not the move.
     */
    public static VertexFormat particleFormat() {
        return drawsMotion() ? ChimeraVertexFormats.MOVING_PARTICLE : DefaultVertexFormat.PARTICLE;
    }

    /**
     * Builds a host-layout lane, such as lines or leads, on its contract's vertex format. A shadow-pass lane is
     * built as shadow_entities is, into the shadow map's attachments with the shadow blend.
     */
    public static PackParticle buildHostLayout(
            PackProgramPlan plan, PackAdvancedResourcePlan advancedResources, PackStorageBufferOwner storageOwner
    ) {
        if (plan == null) return null;
        VertexFormat format = hostLayoutFormat(plan.familyAdapter().vertexContract());
        if (!plan.familyAdapter().stage().shadowPass()) {
            return buildParticle(plan, "pack_" + plan.name(), format, advancedResources, storageOwner);
        }
        PackEntity shadow = buildEntityLike(plan, UniformRegistry.Stage.SHADOW_ENTITY,
                "pack_" + plan.name(),
                format, advancedResources, storageOwner);
        return shadow == null ? null : new PackParticle(shadow.pipeline(), shadow.samplerSlots(),
                shadow.convertedVertex(), shadow.convertedFragment(), shadow.outputPlan(), shadow.imageBindings(),
                shadow.readsTangent());
    }

    /**
     * The vertex format a host-layout contract draws on: the host's own, or for beacon beams the block layout
     * widened as Iris widens it to TERRAIN.
     */
    public static VertexFormat hostLayoutFormat(FamilyAdapterPlan.VertexContract contract) {
        return switch (contract) {
            case HOST_LINE -> DefaultVertexFormat.POSITION_COLOR_NORMAL;
            case HOST_GLINT -> DefaultVertexFormat.POSITION_TEX;
            case HOST_LIGHTNING -> DefaultVertexFormat.POSITION_COLOR;
            case HOST_BEACON -> ChimeraVertexFormats.EXTENDED_BLOCK;
            case HOST_LEASH, HOST_TEXT_BACKGROUND -> DefaultVertexFormat.POSITION_COLOR_LIGHTMAP;
            case HOST_TEXT -> DefaultVertexFormat.POSITION_COLOR_TEX_LIGHTMAP;
            case HOST_WATER_MASK -> DefaultVertexFormat.POSITION;
            case HOST_POSITION_TEX -> DefaultVertexFormat.POSITION_TEX;
            case HOST_POSITION_TEX_COLOR -> DefaultVertexFormat.POSITION_TEX_COLOR;
            default -> throw new IllegalArgumentException("not a host-layout contract: " + contract);
        };
    }

    /** The same glint program for first-person glint, under the hand projection. */
    public static PackParticle buildHandGlint(
            PackProgramPlan plan, PackAdvancedResourcePlan advancedResources, PackStorageBufferOwner storageOwner
    ) {
        if (plan == null || plan.convertedVertex() == null) return null;
        String vertex;
        try {
            vertex = EntityVertexBridge.handGlintVertex(plan.convertedVertex());
        } catch (IllegalArgumentException unsupported) {
            return null;
        }
        return buildParticle(plan, "pack_" + plan.name() + "_hand",
                DefaultVertexFormat.POSITION_TEX, vertex, advancedResources, storageOwner);
    }

    static PackParticle buildParticle(
            PackProgramPlan plan, String pipelineName, VertexFormat format,
            PackAdvancedResourcePlan advancedResources, PackStorageBufferOwner storageOwner
    ) {
        return buildParticle(plan, pipelineName, format, plan == null ? null : plan.convertedVertex(),
                advancedResources, storageOwner);
    }

    static PackParticle buildParticle(
            PackProgramPlan plan, String pipelineName, VertexFormat format,
            String convertedVertex, PackAdvancedResourcePlan advancedResources, PackStorageBufferOwner storageOwner
    ) {
        BuiltGeometry built = buildGeometry(plan, UniformRegistry.Stage.PARTICLE,
                pipelineName, format,
                convertedVertex, advancedResources, storageOwner);
        return built == null ? null
                : new PackParticle(built.pipeline(), built.samplerSlots(), built.vertexSource(),
                built.fragmentSource(), built.outputPlan(), built.imageBindings(), built.readsTangent());
    }
}
