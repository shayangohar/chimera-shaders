// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import com.mojang.blaze3d.systems.RenderSystem;
import net.chimera.render.PackLodInputs;
import net.chimera.shaderpack.BiomeIds;
import net.chimera.shaderpack.PackBlendPlan;
import net.chimera.shaderpack.PackDirectives;
import net.chimera.shaderpack.PackItemIdResolver;
import net.chimera.shaderpack.PackRenderingPhase;
import net.chimera.shaderpack.PackRuntimeSettings;
import net.chimera.shaderpack.UniformRegistry;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import net.vulkanmod.vulkan.VRenderSystem;
import net.vulkanmod.vulkan.shader.PipelineState;
import net.vulkanmod.vulkan.util.MappedBuffer;
import org.joml.Matrix3f;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.DoubleSupplier;
import java.util.function.IntToDoubleFunction;

/** The frame's engine values, captured once on the render thread and shared by every pack uniform supplier. */
final class PackFrameState {
    static final int FRAME_COUNTER_WRAP = 720720;
    static final float FRAME_TIME_COUNTER_WRAP = 3600.0f;
    static final double CAMERA_WALK_RANGE = 30000.0;
    static final double CAMERA_TELEPORT_RANGE = 1000.0;

    private final Matrix4f modelView = new Matrix4f();
    private final Matrix4f rasterProjection = new Matrix4f();
    private final Matrix4f projection = new Matrix4f();
    private final Matrix4f previousModelView = new Matrix4f();
    private final Matrix4f previousProjection = new Matrix4f();
    private final Matrix4f motionClip = new Matrix4f();
    private final Matrix4f previousMotionClip = new Matrix4f();
    private final Matrix4f previousClipMotion = new Matrix4f();
    private final Matrix4d clipToPlayer = new Matrix4d();
    private final Matrix4d clipToPrevious = new Matrix4d();
    private final Matrix4f modelViewInverse = new Matrix4f();
    private final Matrix4f normalMatrix = new Matrix4f();
    private final Matrix3f normalScratch = new Matrix3f();
    private final Matrix4f projectionInverse = new Matrix4f();
    private final Matrix4f previousModelViewInverse = new Matrix4f();
    private final Matrix4f previousProjectionInverse = new Matrix4f();
    private final Matrix4f mvp = new Matrix4f();
    private final Matrix4f textureMatrix = new Matrix4f();
    private final Matrix4f shadowModelView = new Matrix4f();
    private final Matrix4f shadowProjection = new Matrix4f();
    private final Matrix4f shadowModelViewInverse = new Matrix4f();
    private final Matrix4f shadowProjectionInverse = new Matrix4f();
    private final float[] matrixScratch = new float[16];

    private final CameraOrigin cameraOrigin = new CameraOrigin();
    private final Vector3f eyePosition = new Vector3f();
    private final Vector3f relativeEyePosition = new Vector3f();
    private final Vector3f playerLookVector = new Vector3f();
    private final Vector3f sunPosition = new Vector3f(0.0f, 1.0f, 0.0f);
    private final Vector3f moonPosition = new Vector3f(0.0f, -1.0f, 0.0f);
    private final Vector3f shadowLightPosition = new Vector3f(0.0f, 1.0f, 0.0f);
    private final Vector3f upPosition = new Vector3f(0.0f, 1.0f, 0.0f);
    private final Vector3f skyColor = new Vector3f(0.0f, 0.0f, 0.0f);
    private final Vector3f sunLightVector = new Vector3f(0.0f, 1.0f, 0.0f);
    /** Camera-relative; w is 1 while a bolt renders. */
    private final Vector4f lightningBoltPosition = new Vector4f();
    private final IrisPlayerState irisPlayer = new IrisPlayerState();
    private final HeldItemState heldItems = new HeldItemState();
    private final IrisWorldState irisWorld = new IrisWorldState();
    private final SelectedBlockState selectedBlock = new SelectedBlockState();
    private final LodUniforms lods = new LodUniforms();
    private final IrisDrawState drawState = new IrisDrawState();
    /** Value groups that serve their own names outside the table. */
    private final List<FrameValueSource> sources = List.of(irisPlayer, heldItems, irisWorld, selectedBlock,
            drawState);
    /** As Iris builds it; its Z is sunLightVector. */
    private final Matrix4f shadowLightRotation = new Matrix4f().rotateX((float) Math.toRadians(90.0));
    private final float[] fogColor = new float[4];
    private final float[] shaderColor = new float[4];
    private final float[] lightDirection0 = new float[3];
    private final float[] lightDirection1 = new float[3];
    /** DLSS's sub-pixel jitter in clip units; zero on frames DLSS doesn't upscale. */
    private final float[] clipJitter = new float[2];

    private final int[] eyeBrightness = new int[2];
    // the block atlas per frame, per draw for entities
    private final int[] atlasSize = new int[2];
    private final int[] eyeBrightnessSmooth = new int[2];
    private final int[] cameraPositionInt = new int[3];
    private final int[] previousCameraPositionInt = new int[3];
    private final float[] cameraPositionFract = new float[3];
    private final float[] previousCameraPositionFract = new float[3];
    private PackRuntimeSettings runtimeSettings = PackRuntimeSettings.empty();
    private PackRuntimeSettings.Session session = runtimeSettings.newSession();
    // smoothing half-lives
    private PackDirectives directives = PackDirectives.DEFAULTS;

    private ClientLevel lastLevel;
    private boolean viewInitialized;
    /** How often last frame's view was seeded from the current one: at a resize, a level change, a reload. */
    private int historyEpoch;
    private int frameCounter;
    private float frameTime;
    private float frameTimeCounter;
    /** The frameTimeCounter packs read last frame. */
    private float previousFrameTimeCounter;
    private int worldTime;
    private int worldDay;
    private int moonPhase;
    private float rainStrength;
    private float thunderStrength;
    private float sunAngle01;
    private float shadowAngle01;
    private float sunPathRotation;
    private float sunPathOffset;
    private float screenBrightness;
    private float blindness;
    private float darknessLightFactor;
    private float darknessFactor;
    private float nightVision;
    private float wetness;
    private float eyeAltitude;
    private int biomeId;
    private int biomeCategory;
    private int biomePrecipitation;
    private float viewWidth;
    private float viewHeight;
    private float aspectRatio;
    private float farPlane;
    private float fogStart;
    private float fogEnd;
    private float alphaCutout;
    // per draw: the host entity pipeline's ALPHA_CUTOUT, 0 where it has none
    private float entityAlphaReference;
    // per draw, for host-layout lanes
    private int hostEntityId;
    // the glint strength option (Iris isGlint gl_Color)
    private float glintAlpha = 1.0F;
    private PackRenderingPhase renderingPhase = PackRenderingPhase.NONE;
    /** The renderStage a Colorwheel lane's draw reports in place of the phase's, or -1. */
    private int colorwheelStage = -1;
    private int bedrockLevel;
    private float screenSizeWidth;
    private float screenSizeHeight;
    private int lastViewportWidth;
    private int lastViewportHeight;
    private int isEyeInWater;
    private int dimension;
    private int heightLimit;
    private int logicalHeightLimit;
    private int hasCeiling;
    private int hasSkylight;
    private float ambientLight;
    private float cloudHeight;
    private float biomeTemperature;
    private float rainfall;
    private float nearPlane = 0.05f;
    private boolean smoothingStarted;
    private float wetnessValue;
    private float eyeBrightnessBlockSmooth;
    private float eyeBrightnessSkySmooth;

    /** A matrix's components are column-major, as GLSL and Iris number them. */
    record FrameValue(int width, IntToDoubleFunction component) {}

    /** By uniform name; aliases share one entry. */
    private final Map<String, FrameValue> values = buildValues();

    private Map<String, FrameValue> buildValues() {
        Map<String, FrameValue> table = new HashMap<>();
        scalar(table, () -> frameTime, "frameTime");
        scalar(table, () -> frameTimeCounter, "frameTimeCounter");
        scalar(table, () -> frameCounter, "frameCounter");
        scalar(table, () -> colorwheelStage >= 0 ? colorwheelStage : renderingPhase.ordinal(), "renderStage");
        scalar(table, () -> worldTime, "worldTime");
        scalar(table, () -> worldDay, "worldDay");
        scalar(table, () -> moonPhase, "moonPhase");
        scalar(table, () -> rainStrength, "rainStrength");
        scalar(table, () -> thunderStrength, "thunderStrength");
        scalar(table, () -> wetness, "wetness");
        scalar(table, () -> sunAngle01, "sunAngle");
        scalar(table, () -> shadowAngle01, "shadowAngle");
        scalar(table, () -> dimension, "dimension");
        scalar(table, () -> bedrockLevel, "bedrockLevel");
        scalar(table, () -> heightLimit, "heightLimit");
        scalar(table, () -> logicalHeightLimit, "logicalHeightLimit");
        scalar(table, () -> hasCeiling, "hasCeiling");
        scalar(table, () -> hasSkylight, "hasSkylight");
        scalar(table, () -> ambientLight, "ambientLight");
        scalar(table, () -> cloudHeight, "cloudHeight");
        scalar(table, () -> biomeTemperature, "temperature");
        scalar(table, () -> rainfall, "rainfall");
        scalar(table, () -> viewWidth, "viewWidth");
        scalar(table, () -> viewHeight, "viewHeight");
        scalar(table, () -> aspectRatio, "aspectRatio");
        scalar(table, () -> nearPlane, "near");
        scalar(table, () -> farPlane, "far");
        scalar(table, () -> blindness, "blindness");
        scalar(table, () -> darknessFactor, "darknessFactor");
        scalar(table, () -> darknessLightFactor, "darknessLightFactor");
        scalar(table, () -> nightVision, "nightVision");
        scalar(table, () -> screenBrightness, "screenBrightness");
        scalar(table, () -> isEyeInWater, "isEyeInWater");
        scalar(table, () -> eyeAltitude, "eyeAltitude");
        scalar(table, () -> biomeId, "biome");
        scalar(table, () -> biomeCategory, "biome_category");
        scalar(table, () -> biomePrecipitation, "biome_precipitation");
        scalar(table, () -> fogStart, "fogStart", "FogStart");
        scalar(table, () -> fogEnd, "fogEnd", "FogEnd");
        scalar(table, () -> alphaCutout, "AlphaCutout");
        scalar(table, () -> entityAlphaReference, UniformRegistry.ENTITY_ALPHA_REFERENCE);
        scalar(table, () -> glintAlpha, UniformRegistry.GLINT_ALPHA);
        scalar(table, () -> hostEntityId, UniformRegistry.HOST_ENTITY_ID);
        scalar(table, lods::nearPlane, "dhNearPlane");
        scalar(table, lods::farPlane, "dhFarPlane");
        scalar(table, lods::renderDistance, "dhRenderDistance");

        vector(table, 3, component -> componentOf(cameraOrigin.x, cameraOrigin.y, cameraOrigin.z, component),
                "cameraPosition");
        vector(table, 3, component -> componentOf(cameraOrigin.previousX, cameraOrigin.previousY,
                cameraOrigin.previousZ, component), "previousCameraPosition");
        ints(table, cameraPositionInt, "cameraPositionInt");
        ints(table, previousCameraPositionInt, "previousCameraPositionInt");
        floats(table, cameraPositionFract, "cameraPositionFract");
        floats(table, previousCameraPositionFract, "previousCameraPositionFract");
        vector(table, eyePosition, "eyePosition");
        vector(table, relativeEyePosition, "relativeEyePosition");
        vector(table, playerLookVector, "playerLookVector");
        vector(table, sunPosition, "sunPosition");
        vector(table, moonPosition, "moonPosition");
        vector(table, shadowLightPosition, "shadowLightPosition");
        vector(table, upPosition, "upPosition");
        vector(table, skyColor, "skyColor");
        vector(table, 4, lightningBoltPosition::get, "lightningBoltPosition");
        ints(table, eyeBrightness, "eyeBrightness");
        ints(table, eyeBrightnessSmooth, "eyeBrightnessSmooth");
        ints(table, atlasSize, "atlasSize");
        floats(table, fogColor, "fogColor", "FogColor");
        vector(table, 2, component -> component == 0 ? screenSizeWidth : screenSizeHeight,
                "screenSize", "ScreenSize");
        floats(table, shaderColor, "ColorModulator");
        floats(table, lightDirection0, "Light0_Direction");
        floats(table, lightDirection1, "Light1_Direction");
        floats(table, clipJitter, UniformRegistry.CLIP_JITTER);
        matrices(table);
        return Map.copyOf(table);
    }

    private void matrices(Map<String, FrameValue> table) {
        matrix(table, modelView, "gbufferModelView", "ModelViewMat");
        matrix(table, modelViewInverse, "gbufferModelViewInverse", UniformRegistry.MODEL_VIEW_INVERSE);
        matrix(table, normalMatrix, UniformRegistry.NORMAL_MATRIX);
        matrix(table, previousModelView, "gbufferPreviousModelView");
        matrix(table, projection, "gbufferProjection");
        matrix(table, projectionInverse, "gbufferProjectionInverse");
        matrix(table, previousProjection, "gbufferPreviousProjection");
        matrix(table, lods.projection, "dhProjection");
        matrix(table, lods.projectionInverse, "dhProjectionInverse");
        matrix(table, lods.previousProjection, "dhPreviousProjection");
        matrix(table, rasterProjection, "ProjMat");
        matrix(table, mvp, "MVP");
        matrix(table, textureMatrix, "TextureMat");
        matrix(table, shadowModelView, "shadowModelView");
        matrix(table, shadowModelViewInverse, "shadowModelViewInverse");
        matrix(table, shadowProjection, "shadowProjection");
        matrix(table, shadowProjectionInverse, "shadowProjectionInverse");
    }

    private static void scalar(Map<String, FrameValue> table, DoubleSupplier value, String... names) {
        serve(table, new FrameValue(1, component -> value.getAsDouble()), names);
    }

    private static void vector(Map<String, FrameValue> table, int width, IntToDoubleFunction component,
                               String... names) {
        serve(table, new FrameValue(width, component), names);
    }

    private static void vector(Map<String, FrameValue> table, Vector3f value, String... names) {
        vector(table, 3, component -> componentOf(value.x, value.y, value.z, component), names);
    }

    private static void ints(Map<String, FrameValue> table, int[] values, String... names) {
        vector(table, values.length, component -> values[component], names);
    }

    private static void floats(Map<String, FrameValue> table, float[] values, String... names) {
        vector(table, values.length, component -> values[component], names);
    }

    private static void matrix(Map<String, FrameValue> table, Matrix4f matrix, String... names) {
        vector(table, 16, component -> matrix.get(component / 4, component % 4), names);
    }

    private static void serve(Map<String, FrameValue> table, FrameValue value, String... names) {
        for (String name : names) {
            if (table.put(name, value) != null) throw new IllegalStateException("frame value served twice: " + name);
        }
    }

    private static void put(MappedBuffer target, int component, double value, boolean integral) {
        if (integral) {
            target.putInt(component * 4, (int) value);
        } else {
            target.putFloat(component * 4, (float) value);
        }
    }

    private static double componentOf(float x, float y, float z, int component) {
        return component == 0 ? x : component == 1 ? y : z;
    }

    /** Zero, matrices included, as GL leaves a uniform Iris never sets. */
    private static void writeDefault(String type, MappedBuffer target) {
        for (int i = 0; i < UniformRegistry.pipelineCount(type); i++) {
            target.putInt(i * 4, 0);
        }
    }

    /** Resets temporal state when the level changes; true when it did. */
    boolean prepareLevel(ClientLevel level) {
        if (level == this.lastLevel) {
            return false;
        }
        this.lastLevel = level;
        resetTemporalState();
        return true;
    }

    void resetSession() {
        this.lastLevel = null;
        this.session.reset();
        resetTemporalState();
        irisWorld.resetProgramFog();
    }

    void installRuntimeSettings(PackRuntimeSettings settings) {
        this.runtimeSettings = settings == null ? PackRuntimeSettings.empty() : settings;
        this.session = this.runtimeSettings.newSession();
    }

    void installDirectives(PackDirectives directives) {
        this.directives = directives == null ? PackDirectives.DEFAULTS : directives;
    }

    void installHeldItems(PackItemIdResolver items, boolean oldHandLight) {
        heldItems.install(items, oldHandLight);
    }

    /** Captures the frame; viewWidth and viewHeight report the pack's render size. */
    void begin(Minecraft minecraft, Camera camera, float partialTick, Matrix4f capturedModelView,
               Matrix4f capturedProjection, float deltaSeconds, int renderWidth, int renderHeight) {
        advanceFrameTime(deltaSeconds);
        this.frameCounter = (this.frameCounter + 1) % FRAME_COUNTER_WRAP;

        boolean viewportChanged = updateViewport(renderWidth, renderHeight);
        int[] blockAtlas = AtlasSizes.blocks();
        setAtlasSize(blockAtlas[0], blockAtlas[1]);
        captureMatrices(capturedModelView, capturedProjection);
        captureHostState();

        var position = camera.getPosition();
        advanceCamera(position.x, position.y, position.z, viewportChanged);
        writeObjectMotion(renderWidth, renderHeight);
        irisPlayer.capture(minecraft, frameTime);
        lods.captureDistance(minecraft.options.getEffectiveRenderDistance());
        irisWorld.capture(minecraft, partialTick);
        selectedBlock.capture(minecraft);
        heldItems.capture(minecraft);

        Entity cameraEntity = minecraft.getCameraEntity();
        if (cameraEntity == null) {
            this.eyePosition.set((float) position.x, (float) position.y, (float) position.z);
            this.playerLookVector.zero();
            this.eyeBrightness[0] = 0;
            this.eyeBrightness[1] = 0;
            this.blindness = 0.0f;
            this.darknessFactor = 0.0f;
        } else {
            var eye = cameraEntity.getEyePosition(partialTick);
            this.eyePosition.set((float) eye.x, (float) eye.y, (float) eye.z);
            var look = cameraEntity instanceof LivingEntity living
                    ? living.getViewVector(partialTick) : cameraEntity.getForward();
            this.playerLookVector.set((float) look.x, (float) look.y, (float) look.z);
            if (cameraEntity instanceof LivingEntity living) {
                this.blindness = blindness(living);
                this.darknessFactor = darknessFactor(living, partialTick);
            } else {
                this.blindness = 0.0f;
                this.darknessFactor = 0.0f;
            }
            captureEyeBrightness(minecraft.level, eye.x, eye.y, eye.z);
        }
        this.relativeEyePosition.set((float) position.x - this.eyePosition.x,
                (float) position.y - this.eyePosition.y,
                (float) position.z - this.eyePosition.z);
        this.isEyeInWater = eyeInWater(camera.getFluidInCamera());
        this.nightVision = nightVision(minecraft, cameraEntity, partialTick);
        this.darknessLightFactor = darknessLightFactor(minecraft, partialTick);
        this.screenBrightness = minecraft.options.gamma().get().floatValue();
        this.glintAlpha = minecraft.options.glintStrength().get().floatValue();

        captureWorld(minecraft.level, minecraft, camera, partialTick);
        evaluateCustomValues();
    }

    void updateShadow(Matrix4f modelView, Matrix4f projection) {
        if (modelView != null) {
            this.shadowModelView.set(modelView);
            invertOrIdentity(this.shadowModelView, this.shadowModelViewInverse);
        }
        if (projection != null) {
            this.shadowProjection.set(projection);
            invertOrIdentity(this.shadowProjection, this.shadowProjectionInverse);
        }
    }

    /** The pack's sun path, which the shadow matrix and the celestial frame both follow. */
    void installSunPath(float rotationDegrees, float offsetDegrees) {
        this.sunPathRotation = rotationDegrees;
        this.sunPathOffset = offsetDegrees;
    }

    float sunPathRotation() { return sunPathRotation; }
    float frameTimeCounter() { return frameTimeCounter; }

    /** World-space; the shadow matrix looks along it. */
    Vector3f sunLightVector() {
        return sunLightVector;
    }

    Matrix4f shadowLightRotation() {
        return shadowLightRotation;
    }

    /** Writes in the type the pack declared. */
    void write(UniformRegistry.UniformDescriptor descriptor, String type, MappedBuffer target) {
        String name = descriptor.sourceKey();
        boolean integral = type.startsWith("i") || type.equals("bool");
        if (name.startsWith("custom:")) {
            int index = runtimeSettings.indexOf(descriptor.name());
            int width = runtimeSettings.widthOf(descriptor.name());
            for (int lane = 0; lane < Math.max(width, 1); lane++) {
                put(target, lane, index < 0 ? 0.0 : session.values()[index + lane], integral);
            }
            return;
        }
        FrameValueSource source = sourceOf(name);
        if (source != null) {
            source.write(name, type, target);
            return;
        }
        FrameValue value = values.get(name);
        if (value == null) {
            writeDefault(type, target);
            return;
        }
        int count = Math.min(value.width(), UniformRegistry.pipelineCount(type));
        for (int component = 0; component < count; component++) {
            put(target, component, value.component().applyAsDouble(component), integral);
        }
    }

    /** Custom values never reach this table; a pack may not declare one under an engine name. */
    double value(String name, int component) {
        FrameValueSource source = sourceOf(name);
        if (source != null) {
            return source.value(name, component);
        }
        FrameValue value = values.get(name);
        if (value == null) {
            return component < 0 ? 0.0 : Double.NaN;
        }
        int index = Math.max(component, 0);
        return index < value.width() ? value.component().applyAsDouble(index) : Double.NaN;
    }

    private FrameValueSource sourceOf(String name) {
        for (FrameValueSource source : sources) {
            if (source.names().contains(name)) return source;
        }
        return null;
    }

    static int wrapFrameCounter(int value) {
        return Math.floorMod(value, FRAME_COUNTER_WRAP);
    }
    static float wrapFrameTimeCounter(float value) {
        return value >= FRAME_TIME_COUNTER_WRAP ? 0.0f : value;
    }

    void advanceFrameTime(float deltaSeconds) {
        // as in Iris, frameTime is the whole elapsed frame, stalls included, and frameTimeCounter resets hourly
        this.frameTime = Math.max(deltaSeconds, 0.0f);
        this.previousFrameTimeCounter = this.frameTimeCounter;
        this.frameTimeCounter = wrapFrameTimeCounter(this.frameTimeCounter + this.frameTime);
    }

    static float quantizedFrameSeconds(long elapsedNanos) {
        return (float) (Math.max(elapsedNanos, 0L) / 1_000_000L) / 1000.0f;
    }

    static double cameraShift(double value, double previous) {
        if (Math.abs(value) > CAMERA_WALK_RANGE
                || Math.abs(value - previous) > CAMERA_TELEPORT_RANGE) {
            return -(value - (value % CAMERA_WALK_RANGE));
        }
        return 0.0;
    }

    // the camera entity's effects, as Iris's CommonUniforms reads them
    private static float nightVision(Minecraft minecraft, Entity cameraEntity, float partialTick) {
        if (cameraEntity instanceof LivingEntity living
                && living.hasEffect(MobEffects.NIGHT_VISION)) {
            return clamp(GameRenderer.getNightVisionScale(living, partialTick), 0.0f, 1.0f);
        }
        if (minecraft.player != null && minecraft.player.getWaterVision() > 0.0f
                && minecraft.player.hasEffect(MobEffects.CONDUIT_POWER)) {
            return clamp(minecraft.player.getWaterVision(), 0.0f, 1.0f);
        }
        return 0.0f;
    }

    private static float darknessLightFactor(Minecraft minecraft, float partialTick) {
        if (minecraft.player == null) {
            return 0.0f;
        }
        float scale = minecraft.options.darknessEffectScale().get().floatValue();
        float gamma = darknessFactor(minecraft.player, partialTick) * scale;
        float darkness = Math.max(0.0f,
                (float) Math.cos((minecraft.player.tickCount - partialTick)
                        * (float) Math.PI * 0.025f) * 0.45f * gamma);
        return darkness * scale;
    }

    private static float darknessFactor(LivingEntity living, float partialTick) {
        var effect = living.getEffect(MobEffects.DARKNESS);
        return effect == null ? 0.0F : effect.getBlendFactor(living, partialTick);
    }

    private static float blindness(LivingEntity living) {
        var effect = living.getEffect(MobEffects.BLINDNESS);
        if (effect == null) {
            return 0.0f;
        }
        return effect.isInfiniteDuration() ? 1.0f
                : clamp(effect.getDuration() / 20.0f, 0.0f, 1.0f);
    }

    /** Iris 1.8.14's isEyeInWater, a spectator's lava included; newer Iris reads that as 0. */
    static int eyeInWater(FogType type) {
        return switch (type) {
            case WATER -> 1;
            case LAVA -> 2;
            case POWDER_SNOW -> 3;
            default -> 0;
        };
    }

    static float smooth(float current, float target, float halfLifeUp,
                        float halfLifeDown, float deltaSeconds) {
        if (deltaSeconds <= 0.0f) {
            return current;
        }
        float halfLife = target > current ? halfLifeUp : halfLifeDown;
        if (halfLife <= 0.0f) {
            return target;
        }
        float factor = 1.0f - (float) Math.exp(-Math.log(2.0)
                * deltaSeconds / (halfLife * 0.1f));
        return current + (target - current) * factor;
    }

    static void invertOrIdentityForTest(Matrix4f source, Matrix4f destination) {
        invertOrIdentity(source, destination);
    }

    private void captureMatrices(Matrix4f capturedModelView, Matrix4f capturedProjection) {
        rotateView(capturedModelView, capturedProjection);
        updateViewMatrices();
        MappedBuffer textureMatrixBuffer = VRenderSystem.getTextureMatrix();
        for (int index = 0; index < 16; index++) {
            matrixScratch[index] = textureMatrixBuffer.getFloat(index * 4);
        }
        textureMatrix.set(matrixScratch);
    }

    private void updateViewMatrices() {
        invertOrIdentity(modelView, modelViewInverse);
        inverseTranspose(modelView, normalScratch, normalMatrix);
        invertOrIdentity(projection, projectionInverse);
        invertOrIdentity(previousModelView, previousModelViewInverse);
        invertOrIdentity(previousProjection, previousProjectionInverse);
        lods.follow(viewInitialized ? PackLodInputs.distances() : null, projection, previousProjection);
        mvp.set(rasterProjection).mul(modelView);
    }

    /** Shifts current into previous; the first frame after a reset seeds previous from current. */
    private void rotateView(Matrix4f capturedModelView, Matrix4f capturedProjection) {
        if (capturedModelView == null || capturedProjection == null) {
            if (!viewInitialized) {
                modelView.identity();
                rasterProjection.identity();
                projection.identity();
                previousModelView.identity();
                previousProjection.identity();
            }
            return;
        }
        if (!viewInitialized) {
            modelView.set(capturedModelView);
            projection.set(capturedProjection);
            mapDepthToVulkanRange(projection, rasterProjection);
            previousModelView.set(capturedModelView);
            previousProjection.set(projection);
            historyEpoch++;
        } else {
            previousModelView.set(modelView);
            previousProjection.set(projection);
            modelView.set(capturedModelView);
            projection.set(capturedProjection);
            mapDepthToVulkanRange(projection, rasterProjection);
        }
        viewInitialized = true;
    }

    /** The host's form of a GL projection: Reforged's applyProjectionMatrix maps [-1,1] depth onto [0,1]. */
    private static void mapDepthToVulkanRange(Matrix4f legacy, Matrix4f destination) {
        destination.set(legacy);
        destination.m02(0.5f * (legacy.m02() + legacy.m03()));
        destination.m12(0.5f * (legacy.m12() + legacy.m13()));
        destination.m22(0.5f * (legacy.m22() + legacy.m23()));
        destination.m32(0.5f * (legacy.m32() + legacy.m33()));
    }

    /** Skips the host render state. */
    void rotateViewForTest(Matrix4f capturedModelView, Matrix4f capturedProjection) {
        rotateView(capturedModelView, capturedProjection);
        updateViewMatrices();
    }

    Matrix4f modelView() {
        return new Matrix4f(modelView);
    }

    /** gbufferProjection x gbufferModelView, in the legacy GL clip range packs read. */
    Matrix4f cameraViewProjection(Matrix4f dest) {
        return dest.set(projection).mul(modelView);
    }

    /** This frame's camera beside last frame's, both in the depth buffer's range. */
    CameraPair cameraPair() {
        Matrix4f previousRaster = new Matrix4f();
        mapDepthToVulkanRange(previousProjection, previousRaster);
        return new CameraPair(new Matrix4f(rasterProjection), new Matrix4f(modelView), previousRaster,
                new Matrix4f(previousModelView), (float) (cameraOrigin.rawX - cameraOrigin.previousRawX),
                (float) (cameraOrigin.rawY - cameraOrigin.previousRawY),
                (float) (cameraOrigin.rawZ - cameraOrigin.previousRawZ), cameraOrigin.rawX, cameraOrigin.rawY,
                cameraOrigin.rawZ, historyEpoch);
    }

    Matrix4f projectionForTest() {
        return new Matrix4f(projection);
    }

    Matrix4f rasterProjectionForTest() {
        return new Matrix4f(rasterProjection);
    }

    Matrix4f projectionInverseForTest() {
        return new Matrix4f(projectionInverse);
    }

    Matrix4f mvpForTest() {
        return new Matrix4f(mvp);
    }

    Matrix4f previousModelViewForTest() {
        return new Matrix4f(previousModelView);
    }

    Matrix4f previousProjectionForTest() {
        return new Matrix4f(previousProjection);
    }

    /** A resize reseeds the reprojection history and returns true. */
    boolean updateViewport(int width, int height) {
        width = Math.max(width, 1);
        height = Math.max(height, 1);
        boolean resized = lastViewportWidth != 0
                && (lastViewportWidth != width || lastViewportHeight != height);
        lastViewportWidth = width;
        lastViewportHeight = height;
        if (resized) {
            viewInitialized = false;
        }
        screenSizeWidth = width;
        screenSizeHeight = height;
        viewWidth = screenSizeWidth;
        viewHeight = screenSizeHeight;
        aspectRatio = screenSizeWidth / screenSizeHeight;
        return resized;
    }

    /** Serves {@code width} x {@code height} as the view size, and the custom values that read it; no history reset. */
    void serveViewSize(int width, int height) {
        screenSizeWidth = Math.max(width, 1);
        screenSizeHeight = Math.max(height, 1);
        viewWidth = screenSizeWidth;
        viewHeight = screenSizeHeight;
        aspectRatio = screenSizeWidth / screenSizeHeight;
        runtimeSettings.evaluateView(this::value, session);
    }

    /** Serves the frame's own view size again. */
    void restoreViewSize() {
        serveViewSize(lastViewportWidth, lastViewportHeight);
    }

    private void captureHostState() {
        MappedBuffer fog = VRenderSystem.getShaderFogColor();
        for (int i = 0; i < 4; i++) {
            fogColor[i] = fog.getFloat(i * 4);
            shaderColor[i] = VRenderSystem.getShaderColor().getFloat(i * 4);
        }
        MappedBuffer direction0 = VRenderSystem.lightDirection0;
        MappedBuffer direction1 = VRenderSystem.lightDirection1;
        for (int i = 0; i < 3; i++) {
            lightDirection0[i] = direction0.getFloat(i * 4);
            lightDirection1[i] = direction1.getFloat(i * 4);
        }
        alphaCutout = VRenderSystem.alphaCutout;
        setFogRange(RenderSystem.getShaderFogStart(), RenderSystem.getShaderFogEnd());
    }

    private void captureWorld(ClientLevel level, Minecraft minecraft, Camera camera,
                              float partialTick) {
        if (level == null) {
            clearWorldState();
            return;
        }
        worldTime = WorldClock.worldTime(level);
        worldDay = WorldClock.worldDay(level.getDayTime());
        moonPhase = Math.floorMod(worldDay, 8);
        rainStrength = clamp(level.getRainLevel(partialTick), 0.0f, 1.0f);
        thunderStrength = clamp(level.getThunderLevel(partialTick), 0.0f, 1.0f);
        captureCelestial(level, camera, partialTick);
        captureLightningBolt(level, camera, partialTick);
        dimension = dimensionOrdinal(level);
        bedrockLevel = level.dimensionType().minY();
        heightLimit = level.dimensionType().height();
        logicalHeightLimit = level.dimensionType().logicalHeight();
        hasCeiling = level.dimensionType().hasCeiling() ? 1 : 0;
        hasSkylight = level.dimensionType().hasSkyLight() ? 1 : 0;
        ambientLight = level.dimensionType().ambientLight();
        cloudHeight = level.dimension() == Level.OVERWORLD
                ? 192.0f : 0.0f;
        BlockPos biomePos = BlockPos.containing(cameraOrigin.rawX, cameraOrigin.rawY, cameraOrigin.rawZ);
        var biomeHolder = level.getBiome(biomePos);
        var biome = biomeHolder.value();
        biomeCategory = BiomeIds.category(biomeHolder).ordinal();
        biomeTemperature = biome.getBaseTemperature();
        // the biome's downfall, as Iris BiomeUniforms reads it
        rainfall = biome.getModifiedClimateSettings().downfall();
        eyeAltitude = cameraOrigin.y;
        biomeId = BiomeIds.id(biomeKey(level, biomePos));
        biomePrecipitation = precipitation(biome, biomePos);
        farPlane = Math.max(minecraft.options.getEffectiveRenderDistance(), 1) * 16.0f;
        if (!smoothingStarted) {
            wetnessValue = rainStrength;
            eyeBrightnessBlockSmooth = eyeBrightness[0];
            eyeBrightnessSkySmooth = eyeBrightness[1];
            smoothingStarted = true;
        } else {
            wetnessValue = smooth(wetnessValue, rainStrength,
                    directives.wetnessHalfLife(),
                    directives.drynessHalfLife(), frameTime);
        }
        wetness = wetnessValue;
        if (frameTime > 0.0f) {
            eyeBrightnessBlockSmooth = smooth(eyeBrightnessBlockSmooth,
                    eyeBrightness[0], directives.eyeBrightnessHalfLife(),
                    directives.eyeBrightnessHalfLife(), frameTime);
            eyeBrightnessSkySmooth = smooth(eyeBrightnessSkySmooth,
                    eyeBrightness[1], directives.eyeBrightnessHalfLife(),
                    directives.eyeBrightnessHalfLife(), frameTime);
        }
        eyeBrightnessSmooth[0] = (int) eyeBrightnessBlockSmooth;
        eyeBrightnessSmooth[1] = (int) eyeBrightnessSkySmooth;
    }

    /** The first bolt the level renders, or zero, as in Iris. */
    private void captureLightningBolt(ClientLevel level, Camera camera, float partialTick) {
        lightningBoltPosition.zero();
        for (Entity entity : level.entitiesForRendering()) {
            if (entity instanceof LightningBolt bolt) {
                Vec3 at = bolt.getPosition(partialTick).subtract(camera.getPosition());
                lightningBoltPosition.set((float) at.x, (float) at.y, (float) at.z, 1.0f);
                return;
            }
        }
    }

    /** The sun turns as LevelRenderer.renderSky turns it; the moon sits opposite. */
    private void captureCelestial(ClientLevel level, Camera camera, float partialTick) {
        float sunAngle = level.getTimeOfDay(partialTick) * 360.0F;
        // as Iris's getSkyColor: at the camera entity's position, not the camera's, zero without one
        Entity entity = camera.getEntity();
        Vec3 sky = entity == null ? Vec3.ZERO : level.getSkyColor(entity.position(), partialTick);
        deriveCelestial(sunAngle, sunAngle + 180.0F, (float) sky.x, (float) sky.y, (float) sky.z);
    }

    /** The same derivation from explicit host samples. */
    void setCelestialForTest(float sunAngleDegrees, float moonAngleDegrees,
                             float skyRed, float skyGreen, float skyBlue) {
        deriveCelestial(sunAngleDegrees, moonAngleDegrees, skyRed, skyGreen, skyBlue);
    }

    /** One source for every light value, so a caster and a receiver cannot disagree about the light. */
    private void deriveCelestial(float sunAngleDegrees, float moonAngleDegrees,
                                 float skyRed, float skyGreen, float skyBlue) {
        float lightAngleDegrees = CelestialSnapshot.isDay(sunAngleDegrees)
                ? sunAngleDegrees : moonAngleDegrees;

        sunAngle01 = CelestialSnapshot.angle01(sunAngleDegrees);
        shadowAngle01 = CelestialSnapshot.angle01(lightAngleDegrees);
        CelestialSnapshot.position(modelView, sunPathRotation, sunPathOffset,
                sunAngleDegrees, sunPosition);
        CelestialSnapshot.position(modelView, sunPathRotation, sunPathOffset,
                moonAngleDegrees, moonPosition);
        CelestialSnapshot.position(modelView, sunPathRotation, sunPathOffset,
                lightAngleDegrees, shadowLightPosition);
        CelestialSnapshot.upPosition(modelView, upPosition);
        CelestialSnapshot.lightVector(sunPathRotation, sunPathOffset,
                lightAngleDegrees, sunLightVector);
        CelestialSnapshot.shadowRotation(sunPathRotation, sunPathOffset,
                lightAngleDegrees, shadowLightRotation);
        skyColor.set(skyRed, skyGreen, skyBlue);
    }

    private static ResourceLocation biomeKey(ClientLevel level, BlockPos pos) {
        return level.getBiome(pos).unwrapKey().map(key -> key.location()).orElse(null);
    }

    private static int precipitation(Biome biome, BlockPos pos) {
        return switch (biome.getPrecipitationAt(pos)) {
            case NONE -> 0;
            case RAIN -> 1;
            case SNOW -> 2;
        };
    }

    private void captureEyeBrightness(ClientLevel level, double x, double y, double z) {
        if (level == null) {
            eyeBrightness[0] = 0;
            eyeBrightness[1] = 0;
            return;
        }
        BlockPos block = BlockPos.containing(x, y, z);
        eyeBrightness[0] = level.getBrightness(LightLayer.BLOCK, block) * 16;
        eyeBrightness[1] = level.getBrightness(LightLayer.SKY, block) * 16;
    }

    private void evaluateCustomValues() {
        runtimeSettings.evaluate(this::value, session, frameTime);
    }

    /** Custom values that produced a non-finite result this session. */
    Map<String, String> valueFailures() {
        return session.failures();
    }

    /** True when it changed. */
    boolean setAtlasSize(int width, int height) {
        if (atlasSize[0] == width && atlasSize[1] == height) return false;
        atlasSize[0] = width;
        atlasSize[1] = height;
        return true;
    }

    /** True when gtextureSize or blendFunc changed. */
    boolean setDrawState(int width, int height, PackBlendPlan.Mode programBlend, PipelineState.BlendInfo host) {
        return drawState.set(width, height, programBlend, host);
    }

    /** True when it changed. */
    boolean setEntityAlphaReference(float reference) {
        if (Float.compare(this.entityAlphaReference, reference) == 0) return false;
        this.entityAlphaReference = reference;
        return true;
    }

    boolean setHostEntityId(int entityId) {
        if (this.hostEntityId == entityId) return false;
        this.hostEntityId = entityId;
        return true;
    }

    /** True when it changed. */
    boolean setFogColor(float[] color) {
        if (Arrays.equals(this.fogColor, 0, 4, color, 0, 4)) return false;
        System.arraycopy(color, 0, this.fogColor, 0, 4);
        return true;
    }

    /** True when it changed. */
    boolean setFogRange(float start, float end) {
        if (Float.compare(this.fogStart, start) == 0 && Float.compare(this.fogEnd, end) == 0) return false;
        this.fogStart = start;
        this.fogEnd = end;
        return true;
    }

    void captureFogDensity(Camera camera) {
        irisWorld.captureFogDensity(camera);
    }

    void captureFogShape() {
        irisWorld.captureFogShape();
    }

    /** Each program latches its per-frame fog afresh at its next draw. */
    void beginFogFrame() {
        irisWorld.beginFrame();
    }

    /** True when the served values changed. */
    boolean latchProgramFog(Object program) {
        return irisWorld.latchProgramFog(program, this);
    }

    void setColorwheelStage(int stage) {
        colorwheelStage = stage;
    }

    PackRenderingPhase setRenderingPhase(PackRenderingPhase phase) {
        var previous = renderingPhase;
        renderingPhase = Objects.requireNonNull(phase);
        return previous;
    }

    void clearShadowState() {
        shadowModelView.identity();
        shadowProjection.identity();
        shadowModelViewInverse.identity();
        shadowProjectionInverse.identity();
    }

    private static int dimensionOrdinal(ClientLevel level) {
        if (level.dimension() == Level.OVERWORLD) {
            return 0;
        }
        if (level.dimension() == Level.NETHER) {
            return -1;
        }
        if (level.dimension() == Level.END) {
            return 1;
        }
        return 2;
    }

    private void writeCameraPosition() {
        cameraPositionInt[0] = (int) Math.floor(cameraOrigin.rawX);
        cameraPositionInt[1] = (int) Math.floor(cameraOrigin.rawY);
        cameraPositionInt[2] = (int) Math.floor(cameraOrigin.rawZ);
        previousCameraPositionInt[0] = (int) Math.floor(cameraOrigin.previousRawX);
        previousCameraPositionInt[1] = (int) Math.floor(cameraOrigin.previousRawY);
        previousCameraPositionInt[2] = (int) Math.floor(cameraOrigin.previousRawZ);
        cameraPositionFract[0] = (float) (cameraOrigin.rawX - Math.floor(cameraOrigin.rawX));
        cameraPositionFract[1] = (float) (cameraOrigin.rawY - Math.floor(cameraOrigin.rawY));
        cameraPositionFract[2] = (float) (cameraOrigin.rawZ - Math.floor(cameraOrigin.rawZ));
        previousCameraPositionFract[0] = (float) (cameraOrigin.previousRawX
                - Math.floor(cameraOrigin.previousRawX));
        previousCameraPositionFract[1] = (float) (cameraOrigin.previousRawY
                - Math.floor(cameraOrigin.previousRawY));
        previousCameraPositionFract[2] = (float) (cameraOrigin.previousRawZ
                - Math.floor(cameraOrigin.previousRawZ));
    }

    /** Fills ObjectMotionUniforms; last frame's clip steps back by the camera's move first. */
    private void writeObjectMotion(int renderWidth, int renderHeight) {
        float halfWidth = renderWidth * 0.5F;
        float halfHeight = renderHeight * 0.5F;
        motionClip.scaling(halfWidth, halfHeight, 1.0F).mul(projection).mul(modelView);
        // subtracted in doubles, so the step stays exact far from the origin
        previousMotionClip.scaling(halfWidth, halfHeight, 1.0F).mul(previousProjection).mul(previousModelView)
                .translate((float) (cameraOrigin.rawX - cameraOrigin.previousRawX),
                        (float) (cameraOrigin.rawY - cameraOrigin.previousRawY),
                        (float) (cameraOrigin.rawZ - cameraOrigin.previousRawZ));
        // terrain starts from this frame's raster clip; back to player space in doubles, since its depth row is steep
        clipToPlayer.set(mvp).invert();
        previousClipMotion.set(clipToPrevious.set(previousMotionClip).mul(clipToPlayer));
        ObjectMotionUniforms.set(motionClip, previousMotionClip, halfWidth, halfHeight, previousClipMotion,
                previousFrameTimeCounter);
    }

    /** {@link #writeObjectMotion} at a render size, for tests; ObjectMotionUniforms holds the result. */
    void writeObjectMotionForTest(int renderWidth, int renderHeight) {
        writeObjectMotion(renderWidth, renderHeight);
    }

    private void advanceCamera(double x, double y, double z, boolean reseedHistory) {
        cameraOrigin.advance(x, y, z);
        if (reseedHistory) {
            cameraOrigin.seedPreviousFromCurrent();
        }
        writeCameraPosition();
    }

    void advanceCameraForTest(double x, double y, double z, boolean reseedHistory) {
        advanceCamera(x, y, z, reseedHistory);
    }

    int historyEpoch() {
        return historyEpoch;
    }

    /** How far the camera moved since last frame, in blocks. */
    double cameraStep() {
        return Math.sqrt(square(cameraOrigin.rawX - cameraOrigin.previousRawX)
                + square(cameraOrigin.rawY - cameraOrigin.previousRawY)
                + square(cameraOrigin.rawZ - cameraOrigin.previousRawZ));
    }

    private static double square(double value) {
        return value * value;
    }

    void setClipJitter(float x, float y) {
        clipJitter[0] = x;
        clipJitter[1] = y;
    }

    private void clearCameraState() {
        cameraOrigin.reset();
        eyePosition.zero();
        relativeEyePosition.zero();
        playerLookVector.zero();
        cameraPositionInt[0] = cameraPositionInt[1] = cameraPositionInt[2] = 0;
        previousCameraPositionInt[0] = previousCameraPositionInt[1] = previousCameraPositionInt[2] = 0;
        for (int i = 0; i < 3; i++) {
            cameraPositionFract[i] = 0.0f;
            previousCameraPositionFract[i] = 0.0f;
        }
        eyeBrightness[0] = 0;
        eyeBrightness[1] = 0;
        eyeBrightnessSmooth[0] = 0;
        eyeBrightnessSmooth[1] = 0;
        isEyeInWater = 0;
    }

    private void clearWorldState() {
        worldTime = 0;
        worldDay = 0;
        moonPhase = 0;
        rainStrength = 0.0f;
        thunderStrength = 0.0f;
        sunAngle01 = 0.0f;
        shadowAngle01 = 0.0f;
        farPlane = 0.0f;
        bedrockLevel = 0;
        dimension = 0;
        heightLimit = 0;
        logicalHeightLimit = 0;
        hasCeiling = 0;
        hasSkylight = 0;
        ambientLight = 0.0f;
        cloudHeight = 0.0f;
        biomeTemperature = 0.0f;
        rainfall = 0.0f;
        eyeAltitude = 0.0f;
        biomeId = 0;
        biomeCategory = 0;
        biomePrecipitation = 0;
        sunPosition.set(0.0f, 1.0f, 0.0f);
        moonPosition.set(0.0f, -1.0f, 0.0f);
        shadowLightPosition.set(0.0f, 1.0f, 0.0f);
        upPosition.set(0.0f, 1.0f, 0.0f);
        skyColor.set(0.0f, 0.0f, 0.0f);
        sunLightVector.set(0.0f, 1.0f, 0.0f);
        shadowLightRotation.identity().rotateX((float) Math.toRadians(90.0));
        lightningBoltPosition.zero();
    }

    private void resetTemporalState() {
        cameraOrigin.reset();
        frameCounter = 0;
        frameTime = 0.0f;
        frameTimeCounter = 0.0f;
        previousFrameTimeCounter = 0.0f;
        viewInitialized = false;
        wetnessValue = 0.0f;
        eyeBrightnessBlockSmooth = 0.0f;
        eyeBrightnessSkySmooth = 0.0f;
        smoothingStarted = false;
        modelView.identity();
        rasterProjection.identity();
        projection.identity();
        previousModelView.identity();
        previousProjection.identity();
        modelViewInverse.identity();
        normalMatrix.identity();
        projectionInverse.identity();
        previousModelViewInverse.identity();
        previousProjectionInverse.identity();
        lods.reset();
        mvp.identity();
        textureMatrix.identity();
        lastViewportWidth = 0;
        lastViewportHeight = 0;
        shadowModelView.identity();
        shadowProjection.identity();
        shadowModelViewInverse.identity();
        shadowProjectionInverse.identity();
        clearCameraState();
        clearWorldState();
    }

    /**
     * A plain invert as Iris's, or identity when not finite. Don't threshold the determinant: a 512-block shadow
     * projection has one near 3e-8, and packs undo ftransform() with its true inverse.
     */
    static void invertOrIdentity(Matrix4f source, Matrix4f destination) {
        source.invert(destination);
        if (!destination.isFinite()) destination.identity();
    }

    /** transpose(inverse(mat3(modelView))) in {@code destination}'s upper left; identity when not finite. */
    static void inverseTranspose(Matrix4f modelView, Matrix3f scratch, Matrix4f destination) {
        modelView.get3x3(scratch).invert().transpose();
        if (scratch.isFinite()) destination.set(scratch);
        else destination.identity();
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    /**
     * As in Iris, the origin shifts by 30,000-block multiples past that range or on a teleport, for float
     * precision. The raw values keep the world position for lookups.
     */
    private static final class CameraOrigin {
        double rawX;
        double rawY;
        double rawZ;
        double previousRawX;
        double previousRawY;
        double previousRawZ;
        float x;
        float y;
        float z;
        float previousX;
        float previousY;
        float previousZ;
        double shiftX;
        double shiftZ;
        boolean seeded;

        void advance(double nextX, double nextY, double nextZ) {
            previousRawX = rawX;
            previousRawY = rawY;
            previousRawZ = rawZ;
            rawX = nextX;
            rawY = nextY;
            rawZ = nextZ;
            double currentShiftedX = rawX + shiftX;
            double currentShiftedZ = rawZ + shiftZ;
            double previousShiftedX = previousRawX + shiftX;
            double previousShiftedZ = previousRawZ + shiftZ;
            if (!seeded) {
                previousRawX = rawX;
                previousRawY = rawY;
                previousRawZ = rawZ;
                previousShiftedX = currentShiftedX;
                previousShiftedZ = currentShiftedZ;
                seeded = true;
            }
            double deltaX = cameraShift(currentShiftedX, previousShiftedX);
            double deltaZ = cameraShift(currentShiftedZ, previousShiftedZ);
            shiftX += deltaX;
            shiftZ += deltaZ;
            x = (float) (rawX + shiftX);
            y = (float) rawY;
            z = (float) (rawZ + shiftZ);
            previousX = (float) (previousRawX + shiftX);
            previousY = (float) previousRawY;
            previousZ = (float) (previousRawZ + shiftZ);
        }

        void reset() {
            rawX = rawY = rawZ = previousRawX = previousRawY = previousRawZ = 0.0;
            x = y = z = previousX = previousY = previousZ = 0.0f;
            shiftX = shiftZ = 0.0;
            seeded = false;
        }

        void seedPreviousFromCurrent() {
            previousRawX = rawX;
            previousRawY = rawY;
            previousRawZ = rawZ;
            previousX = x;
            previousY = y;
            previousZ = z;
        }
    }
}
