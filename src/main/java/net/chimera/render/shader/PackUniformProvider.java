// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import net.chimera.ChimeraMod;
import net.chimera.render.ChimeraRenderer;
import net.chimera.render.PackRenderSize;
import net.chimera.shaderpack.PackBlendPlan;
import net.chimera.shaderpack.PackDirectives;
import net.chimera.shaderpack.PackItemIdResolver;
import net.chimera.shaderpack.PackRenderingPhase;
import net.chimera.shaderpack.PackRuntimeSettings;
import net.chimera.shaderpack.UniformRegistry;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.shader.Pipeline;
import net.vulkanmod.vulkan.shader.PipelineState;
import net.vulkanmod.vulkan.texture.VTextureSelector;
import net.vulkanmod.vulkan.texture.VulkanImage;
import net.vulkanmod.vulkan.util.MappedBuffer;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Supplies the uniform buffers pack pipelines read, written from one captured frame state. Suppliers never read
 * game state themselves, so two passes in one frame see the same values.
 */
public final class PackUniformProvider {
    private static final PackUniformProvider INSTANCE = new PackUniformProvider();

    private final Map<UniformKey, Binding> bindings = new HashMap<>();
    private final Set<String> loggedValueFailures = new HashSet<>();
    private final PackFrameState frameState = new PackFrameState();
    private PackRuntimeSettings runtimeSettings = PackRuntimeSettings.empty();
    private long lastFrameNanos;
    private boolean catalogLogged;

    private PackUniformProvider() {}

    public static PackUniformProvider shared() {
        return INSTANCE;
    }

    /** Null when the catalog does not serve the uniform. */
    public Supplier<MappedBuffer> supplier(String name, String type) {
        UniformRegistry.UniformDescriptor descriptor = resolveUniform(name, type);
        if (descriptor == null) return null;
        Binding binding = binding(descriptor, name, type);
        logCatalogOnce();
        return () -> binding.buffer;
    }

    private Binding binding(UniformRegistry.UniformDescriptor descriptor, String name, String type) {
        return bindings.computeIfAbsent(new UniformKey(name, type), key -> {
            Binding created = new Binding(descriptor, type, createBuffer(type));
            frameState.write(descriptor, type, created.buffer);
            return created;
        });
    }

    UniformRegistry.UniformDescriptor boundDescriptor(String name, String type) {
        Binding binding = bindings.get(new UniformKey(name, type));
        return binding == null ? null : binding.descriptor;
    }

    /** A refused custom declaration resolves to nothing, so nothing can serve a substitute value. */
    public static UniformRegistry.UniformDescriptor resolveUniform(String name, String glslType) {
        return UniformRegistry.resolve(name, glslType, INSTANCE.runtimeSettings.customDescriptors());
    }

    /** Captures the frame before any pack pipeline writes, with the matrices given to renderLevel. */
    public static void beginFrame(Camera camera, float partialTick,
                                  Matrix4f modelView, Matrix4f projection) {
        setRenderingPhase(PackRenderingPhase.NONE);
        INSTANCE.updateFrame(camera, partialTick, modelView, projection);
    }

    /** DLSS's jitter for the world's draws this frame, in clip units: the pack's and Chimera's own terrain. */
    public static void setClipJitter(float x, float y) {
        INSTANCE.frameState.setClipJitter(x, y);
        TerrainVertexUniforms.setClipJitter(x, y);
    }

    /** Counts the restarts of the camera's history, at a resize, a level change or a reload; DLSS's follows. */
    public static int cameraHistoryEpoch() {
        return INSTANCE.frameState.historyEpoch();
    }

    /** How far the camera moved since last frame, in blocks. */
    public static double cameraStep() {
        return INSTANCE.frameState.cameraStep();
    }

    /** This frame's world camera beside last frame's. */
    public static CameraPair cameraPair() {
        return INSTANCE.frameState.cameraPair();
    }

    /** Shared with the shadow matrix builder. */
    public static Vector3f currentSunLightVector() {
        return INSTANCE.frameState.sunLightVector();
    }

    public static Matrix4f currentShadowLightRotation() {
        return INSTANCE.frameState.shadowLightRotation();
    }

    public static void installSunPath(float rotationDegrees, float offsetDegrees) {
        INSTANCE.frameState.installSunPath(rotationDegrees, offsetDegrees);
    }

    public static float currentSunPathRotation() { return INSTANCE.frameState.sunPathRotation(); }

    /** Iris SystemTimeUniforms.TIMER, which keeps running while paused. */
    public static float currentFrameTimeCounter() { return INSTANCE.frameState.frameTimeCounter(); }

    /** GL clip range, camera-relative: the view shadow culling keeps casters for, as Iris's frustum reads it. */
    public static Matrix4f currentCameraViewProjection(Matrix4f dest) {
        return INSTANCE.frameState.cameraViewProjection(dest);
    }

    /** Served to the draws that follow, as Iris's dynamic fog uniforms read it at each bind. */
    public static void captureFogDensity(Camera camera) {
        INSTANCE.frameState.captureFogDensity(camera);
        INSTANCE.rewrite(FOG_DENSITY_KEYS);
    }

    /** Serves a view size to the draws that follow, for the post passes after DLSS. */
    public static void serveViewSize(int width, int height) {
        INSTANCE.frameState.serveViewSize(width, height);
        INSTANCE.refreshBindings();
    }

    /** Serves the frame's own view size again. */
    public static void restoreViewSize() {
        INSTANCE.frameState.restoreViewSize();
        INSTANCE.refreshBindings();
    }

    public static void captureFogShape() {
        INSTANCE.frameState.captureFogShape();
    }

    /**
     * Follows each setShaderFogStart and setShaderFogEnd, as Iris does. Read once a frame, terrain would see the
     * Float.MAX_VALUE start setupNoFog left, and linear fog would be zero in the Nether and underwater.
     */
    public static void updateFogRange(float start, float end) {
        if (INSTANCE.frameState.setFogRange(start, end)) INSTANCE.rewrite(FOG_RANGE_KEYS);
    }

    /**
     * Latched after FogRenderer.setupColor, as Iris reads fogColor at a program's first use; read at
     * renderLevel's head it would be the previous frame's colour.
     */
    public static void latchFogColor(float[] color) {
        if (INSTANCE.frameState.setFogColor(color)) INSTANCE.rewrite(FOG_COLOR_KEYS);
    }

    private static final List<UniformKey> FOG_COLOR_KEYS = List.of(new UniformKey("fogColor", "vec3"),
            new UniformKey("fogColor", "vec4"), new UniformKey("FogColor", "vec4"),
            new UniformKey("iris_FogColor", "vec4"));
    private static final List<UniformKey> FOG_DENSITY_KEYS = List.of(new UniformKey("fogMode", "int"),
            new UniformKey("fogDensity", "float"), new UniformKey("iris_FogDensity", "float"));
    private static final List<UniformKey> FOG_RANGE_KEYS = List.of(new UniformKey("fogStart", "float"),
            new UniformKey("FogStart", "float"), new UniformKey("fogEnd", "float"), new UniformKey("FogEnd", "float"));
    private static final List<UniformKey> PROGRAM_FOG_KEYS = List.of(new UniformKey("fogShape", "int"),
            new UniformKey("iris_FogStart", "float"), new UniformKey("iris_FogEnd", "float"));
    private static final List<UniformKey> SHADOW_KEYS = List.of(new UniformKey("shadowModelView", "mat4"),
            new UniformKey("shadowModelViewInverse", "mat4"), new UniformKey("shadowProjection", "mat4"),
            new UniformKey("shadowProjectionInverse", "mat4"));

    /** A null program, a compute dispatch, reads the current values. */
    private void latchProgramFog(Pipeline program) {
        if (frameState.latchProgramFog(program)) rewrite(PROGRAM_FOG_KEYS);
    }

    private void rewrite(List<UniformKey> keys) {
        for (UniformKey key : keys) {
            Binding binding = bindings.get(key);
            if (binding != null) frameState.write(binding.descriptor, binding.type, binding.buffer);
        }
    }

    /** A null matrix keeps the current one. */
    public static void updateShadowState(Matrix4f modelView, Matrix4f projection) {
        INSTANCE.frameState.updateShadow(modelView, projection);
        INSTANCE.rewrite(SHADOW_KEYS);
    }

    /**
     * For the next entity-family draw or shadow terrain layer. The pipeline copies its uniform buffers per draw,
     * so only this binding is rewritten, and only on change.
     */
    public static void updateDrawAlphaReference(float reference) {
        if (!INSTANCE.frameState.setEntityAlphaReference(reference)) return;
        Binding binding = INSTANCE.bindings.get(
                new UniformKey(UniformRegistry.ENTITY_ALPHA_REFERENCE, "float"));
        if (binding != null) {
            INSTANCE.frameState.write(binding.descriptor, binding.type, binding.buffer);
        }
    }

    /** For the next host-layout lane draw. */
    public static void updateDrawEntityId(int entityId) {
        if (!INSTANCE.frameState.setHostEntityId(entityId)) return;
        Binding binding = INSTANCE.bindings.get(new UniformKey(UniformRegistry.HOST_ENTITY_ID, "int"));
        if (binding != null) {
            INSTANCE.frameState.write(binding.descriptor, binding.type, binding.buffer);
        }
    }

    /** Colorwheel's own renderStage for a lane's draws, until cleared with -1. */
    public static void setColorwheelStage(int stage) {
        INSTANCE.frameState.setColorwheelStage(stage);
        Binding binding = INSTANCE.bindings.get(new UniformKey("renderStage", "int"));
        if (binding != null) INSTANCE.frameState.write(binding.descriptor, binding.type, binding.buffer);
    }

    /** Returns the previous phase, for the caller to restore in a finally. */
    public static PackRenderingPhase setRenderingPhase(PackRenderingPhase phase) {
        var previous = INSTANCE.frameState.setRenderingPhase(phase);
        Binding binding = INSTANCE.bindings.get(new UniformKey("renderStage", "int"));
        if (binding != null && previous != phase) {
            INSTANCE.frameState.write(binding.descriptor, binding.type, binding.buffer);
        }
        return previous;
    }

    /**
     * Zero for a plain texture, as Iris answers {@code atlasSize} from unit 0. {@link #restoreFrameAtlasSize} puts
     * the block atlas back once the draw's uniforms are uploaded.
     */
    public static void updateDrawAtlasSize(VulkanImage sampled) {
        int[] size = AtlasSizes.of(sampled);
        INSTANCE.writeAtlasSize(size[0], size[1]);
    }

    /** Per-draw gtextureSize, blendFunc and program fog; only changed bindings are rewritten. */
    public static void updateDrawState(Pipeline pipeline) {
        // no pack pipeline has asked for a uniform yet
        if (INSTANCE.bindings.isEmpty()) return;
        INSTANCE.latchProgramFog(pipeline);
        VulkanImage unit0 = VTextureSelector.getBoundTexture(0);
        if (!INSTANCE.frameState.setDrawState(unit0 == null ? 0 : unit0.width, unit0 == null ? 0 : unit0.height,
                IrisDrawState.programBlend(pipeline), PipelineState.blendInfo)) return;
        INSTANCE.rewrite(DRAW_STATE_KEYS);
    }

    private static final List<UniformKey> DRAW_STATE_KEYS = List.of(
            new UniformKey("gtextureSize", "ivec2"), new UniformKey("blendFunc", "ivec4"));

    /** Records a pack pipeline's {@code blend.<program>} directive for its draws' blendFunc. */
    public static void registerProgramBlend(GraphicsPipeline pipeline, PackBlendPlan.Mode programBlend) {
        IrisDrawState.registerProgramBlend(pipeline, programBlend);
    }

    public static void restoreFrameAtlasSize() {
        int[] size = AtlasSizes.blocks();
        INSTANCE.writeAtlasSize(size[0], size[1]);
    }

    private void writeAtlasSize(int width, int height) {
        if (!frameState.setAtlasSize(width, height)) return;
        Binding binding = bindings.get(new UniformKey("atlasSize", "ivec2"));
        if (binding != null) {
            frameState.write(binding.descriptor, binding.type, binding.buffer);
        }
    }

    /** So stale matrices never describe a host-drawn or invalid shadow map. */
    public static void clearShadowState() {
        INSTANCE.frameState.clearShadowState();
        INSTANCE.rewrite(SHADOW_KEYS);
    }

    public static void installHeldItems(PackItemIdResolver items, boolean oldHandLight) {
        INSTANCE.frameState.installHeldItems(items, oldHandLight);
    }

    /** Bindings are made after this, as the pipelines build, so every name resolves afresh, as in Iris. */
    public static void installRuntimeSettings(PackRuntimeSettings settings) {
        INSTANCE.runtimeSettings = settings == null ? PackRuntimeSettings.empty() : settings;
        INSTANCE.loggedValueFailures.clear();
        INSTANCE.frameState.installRuntimeSettings(INSTANCE.runtimeSettings);
        INSTANCE.refreshBindings();
    }

    public static void installDirectives(PackDirectives directives) {
        INSTANCE.frameState.installDirectives(directives);
    }

    /**
     * Frees every binding. Safe because the session's pipelines are destroyed first and VulkanMod copies a
     * binding's bytes at each upload.
     */
    public static void resetSession() {
        setRenderingPhase(PackRenderingPhase.NONE);
        INSTANCE.lastFrameNanos = 0L;
        INSTANCE.runtimeSettings = PackRuntimeSettings.empty();
        INSTANCE.frameState.installRuntimeSettings(INSTANCE.runtimeSettings);
        INSTANCE.frameState.installDirectives(PackDirectives.DEFAULTS);
        INSTANCE.frameState.resetSession();
        INSTANCE.bindings.values().forEach(binding -> MemoryUtil.memFree(binding.buffer.buffer));
        INSTANCE.bindings.clear();
    }

    public static void writeComputeUniforms(
            List<UniformRegistry.UniformDeclaration> declarations,
            int[] offsets,
            int[] sizes,
            ByteBuffer target
    ) {
        if (declarations == null || target == null) return;
        INSTANCE.latchProgramFog(null);
        for (int index = 0; index < declarations.size(); index++) {
            if (offsets == null || sizes == null || index >= offsets.length || index >= sizes.length) {
                break;
            }
            UniformRegistry.UniformDeclaration declaration = declarations.get(index);
            UniformRegistry.UniformDescriptor descriptor =
                    resolveUniform(declaration.name(), declaration.glslType());
            if (descriptor == null) continue;
            ByteBuffer duplicate = target.duplicate();
            duplicate.position(offsets[index]);
            duplicate.limit(offsets[index] + sizes[index]);
            MappedBuffer mapped = MappedBuffer.createFromBuffer(duplicate.slice());
            INSTANCE.frameState.write(descriptor, declaration.glslType(), mapped);
        }
    }

    private void updateFrame(Camera camera, float partialTick,
                             Matrix4f modelView, Matrix4f projection) {
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        if (frameState.prepareLevel(level)) {
            lastFrameNanos = 0L;
        }

        long now = System.nanoTime();
        float deltaSeconds = lastFrameNanos == 0L
                ? 0.0f
                : PackFrameState.quantizedFrameSeconds(now - lastFrameNanos);
        lastFrameNanos = now;
        frameState.beginFogFrame();
        PackRenderSize size = ChimeraRenderer.packRenderSize();
        frameState.begin(minecraft, camera, partialTick, modelView, projection, deltaSeconds, size.width(),
                size.height());
        logDerivedValueFailures();
        refreshBindings();
    }

    /** Once per session; the value is served as computed, as in Iris, so this is the only sign of it. */
    private void logDerivedValueFailures() {
        for (Map.Entry<String, String> failure : frameState.valueFailures().entrySet()) {
            if (!loggedValueFailures.add(failure.getKey())) {
                continue;
            }
            ChimeraMod.LOGGER.warn("[chimera] pack value {}", failure.getValue());
        }
    }

    /**
     * Every frame, as Iris 1.8.14's CustomUniforms updates non-dynamic uniforms whatever their frequency. Newer
     * Iris refreshes PER_TICK uniforms only on a new tick.
     */
    private void refreshBindings() {
        for (Binding binding : bindings.values()) {
            frameState.write(binding.descriptor, binding.type, binding.buffer);
        }
    }

    private void logCatalogOnce() {
        if (catalogLogged) {
            return;
        }
        catalogLogged = true;
        long live = UniformRegistry.catalog().stream()
                .filter(descriptor -> descriptor.availability() == UniformRegistry.Availability.LIVE)
                .count();
        long defaulted = UniformRegistry.catalog().size() - live;
        ChimeraMod.LOGGER.debug("[chimera] uniform catalog active: live={}, defaulted={}",
                live, defaulted);
    }

    private record UniformKey(String name, String type) {}

    private record Binding(UniformRegistry.UniformDescriptor descriptor,
                           String type, MappedBuffer buffer) {}

    private static MappedBuffer createBuffer(String type) {
        MappedBuffer buffer = new MappedBuffer(bufferSize(type));
        int count = UniformRegistry.pipelineCount(type);
        if (type.startsWith("i")) {
            for (int i = 0; i < count; i++) {
                buffer.putInt(i * 4, 0);
            }
        } else {
            for (int i = 0; i < count; i++) {
                buffer.putFloat(i * 4, type.equals("mat4") && i % 5 == 0 ? 1.0f : 0.0f);
            }
        }
        return buffer;
    }

    private static int bufferSize(String type) {
        return switch (type) {
            case "float", "int", "bool" -> 4;
            case "vec2", "ivec2" -> 8;
            case "vec3", "ivec3" -> 16;
            case "vec4", "ivec4" -> 16;
            case "mat4" -> 64;
            default -> throw new IllegalArgumentException("unsupported pack uniform type: " + type);
        };
    }
}
