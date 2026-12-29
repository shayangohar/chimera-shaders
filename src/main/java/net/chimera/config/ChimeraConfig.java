// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.config;

import net.chimera.ChimeraMod;
import net.chimera.dlss.Ngx;
import net.chimera.fsr.FsrVersion;
import net.chimera.framegen.FrameGenerationMethod;
import net.chimera.framegen.FrameGenerationSettings;
import net.chimera.framegen.ReflexMode;
import net.chimera.framegen.StreamlineStart;
import net.chimera.framegen.StreamlineUse;
import net.chimera.upscale.UpscaleMode;
import net.chimera.upscale.UpscaleSettings;
import net.neoforged.fml.loading.FMLPaths;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Shader settings in {@code config/chimera.properties}, under Iris's keys, and Chimera's upscaling. */
public final class ChimeraConfig {
    /** Iris's default shadow distance and the slider's top, in chunks (IrisVideoSettings.shadowDistance). */
    public static final int MAX_SHADOW_RENDER_DISTANCE = 32;
    public static final int MAX_SHADER_CACHE_MEGABYTES = 1024;
    /** In blocks; the slider ends sooner where the pack's shadows do. */
    public static final int MAX_CREATE_SHADOW_DISTANCE = 512;
    private static final String SHADER_PACK = "shaderPack";
    private static final String ENABLE_SHADERS = "enableShaders";
    private static final String SHADOW_DISTANCE = "maxShadowRenderDistance";
    private static final String COLOR_SPACE = "colorSpace";
    private static final String UPSCALING = "upscaling";
    private static final String DLSS_MODE = "dlssMode";
    private static final String DLSS_MODEL = "dlssModel";
    private static final String FSR_VERSION = "fsrVersion";
    private static final String FSR4 = "fsr4";
    private static final String DLSS_SHARPNESS = "dlssSharpness";
    private static final String DLSS_OBJECT_MOTION = "dlssObjectMotion";
    private static final String DLSS_MIP_BIAS = "dlssMipBias";
    private static final String DLSS_PACK_TAA = "dlssPackTaa";
    private static final String DLSS_FULL_RES_POST = "dlssFullResPost";
    private static final String DLSS_EXTENSIONS = "dlssExtensions";
    private static final Pattern VULKAN_EXTENSION = Pattern.compile("VK_\\w{1,100}");
    private static final String FRAME_GENERATION = "frameGeneration";
    /** Whose Frame Generation is on, or was last. */
    private static final String FRAME_GENERATION_METHOD = "frameGenerationMethod";
    private static final String FRAME_GENERATION_FSR_VERSION = "frameGenerationFsrVersion";
    private static final String FRAME_GENERATION_MULTIPLIER = "frameGenerationMultiplier";
    private static final String REFLEX = "reflex";
    private static final String FRAME_GENERATION_READY = "frameGenerationReady";
    private static final String STREAMLINE_LAUNCHES = "streamlineLaunches";
    private static final String FRAME_GENERATION_MOST = "frameGenerationMost";
    private static final String FRAME_GENERATION_INTERFACE_MASK = "frameGenerationInterfaceMask";
    private static final String TERRAIN_FACE_CULLING = "terrainFaceCulling";
    private static final String SHADOW_TERRAIN_CULLING = "shadowTerrainCulling";
    private static final String TERRAIN_DEPTH_FIRST = "terrainDepthFirst";
    private static final String HIDDEN_TERRAIN_CULLING = "hiddenTerrainCulling";
    private static final String FAST_CHUNK_LOADING = "fastChunkLoading";
    private static final String SHADER_CACHE_MEGABYTES = "shaderCacheMegabytes";
    private static final String FLYWHEEL_INSTANCING = "flywheelInstancing";
    private static final String FLYWHEEL_CHAINS = "flywheelChains";
    private static final String FLYWHEEL_BLOCK_ENTITIES = "flywheelBlockEntities";
    private static final String FLYWHEEL_CULLING = "flywheelCulling";
    private static final String FLYWHEEL_PRELOAD = "flywheelPreload";
    private static final String CREATE_SHADOWS = "createShadows";
    private static final String CREATE_SHADOW_DISTANCE = "createShadowDistance";
    private static ChimeraConfig instance;

    private final Path file;
    private String shaderPack;
    private boolean enableShaders;
    private volatile int maxShadowRenderDistance = MAX_SHADOW_RENDER_DISTANCE;
    private volatile ColorSpace colorSpace = ColorSpace.SRGB;
    private volatile Upscaling upscaling = Upscaling.OFF;
    private volatile UpscaleMode dlssMode = UpscaleSettings.DEFAULT.mode();
    private volatile Ngx.Preset dlssModel = UpscaleSettings.DEFAULT.model();
    private volatile FsrVersion fsrVersion = UpscaleSettings.DEFAULT.fsrVersion();
    private boolean fsr4 = true;
    private volatile int dlssSharpness = UpscaleSettings.DEFAULT.sharpness();
    private volatile ObjectMotion dlssObjectMotion = UpscaleSettings.DEFAULT.objectMotion();
    private volatile int dlssMipBias = UpscaleSettings.DEFAULT.mipBias();
    private volatile boolean dlssPackTaa = UpscaleSettings.DEFAULT.packTaa();
    private volatile boolean dlssFullResPost = UpscaleSettings.DEFAULT.fullResPost();
    private volatile List<String> dlssExtensions = List.of();
    private volatile boolean frameGeneration = FrameGenerationSettings.DEFAULT.enabled();
    private volatile FrameGenerationMethod frameGenerationMethod = FrameGenerationMethod.DLSS;
    private volatile FsrVersion frameGenerationFsrVersion = FrameGenerationSettings.DEFAULT.fsrVersion();
    private volatile int frameGenerationMultiplier = FrameGenerationSettings.DEFAULT.multiplier();
    private volatile ReflexMode reflex = FrameGenerationSettings.DEFAULT.reflex();
    private volatile StreamlineStart streamlineStart = StreamlineStart.AUTO;
    private volatile StreamlineUse streamlineUse = StreamlineUse.NONE;
    private volatile int frameGenerationMost = FrameGenerationSettings.MIN_MULTIPLIER;
    private volatile boolean frameGenerationInterfaceMask = true;
    private volatile boolean terrainFaceCulling = true;
    private volatile boolean shadowTerrainCulling = true;
    private volatile TerrainDepthFirst terrainDepthFirst = TerrainDepthFirst.AUTO;
    private volatile boolean hiddenTerrainCulling = true;
    private volatile boolean fastChunkLoading = true;
    private volatile int shaderCacheMegabytes = 256;
    private volatile boolean flywheelInstancing = true;
    private volatile boolean flywheelChains = true;
    private volatile boolean flywheelBlockEntities = true;
    private volatile boolean flywheelCulling = true;
    private volatile boolean flywheelPreload = true;
    private volatile CreateShadows createShadows = CreateShadows.PACK;
    private volatile int createShadowDistance;

    private ChimeraConfig(Path file) {
        this.file = file;
    }

    public static synchronized ChimeraConfig get() {
        if (instance == null) {
            instance = load(FMLPaths.CONFIGDIR.get().resolve("chimera.properties"));
        }
        return instance;
    }

    static ChimeraConfig load(Path file) {
        ChimeraConfig config = new ChimeraConfig(file);
        if (Files.isRegularFile(file)) {
            Properties properties = new Properties();
            try (InputStream in = Files.newInputStream(file)) {
                properties.load(in);
            } catch (IOException failure) {
                ChimeraMod.LOGGER.warn("[chimera] cannot read {}; starting with no pack", file, failure);
            }
            String pack = properties.getProperty(SHADER_PACK, "").trim();
            config.shaderPack = pack.isEmpty() ? null : pack;
            config.enableShaders = Boolean.parseBoolean(properties.getProperty(ENABLE_SHADERS, "false"));
            config.maxShadowRenderDistance = clamped(properties, SHADOW_DISTANCE, 0, MAX_SHADOW_RENDER_DISTANCE,
                    MAX_SHADOW_RENDER_DISTANCE, file);
            config.colorSpace = named(properties, COLOR_SPACE, ColorSpace.SRGB, file);
            config.upscaling = named(properties, UPSCALING, Upscaling.OFF, file);
            config.dlssMode = named(properties, DLSS_MODE, config.dlssMode, file);
            config.dlssModel = named(properties, DLSS_MODEL, config.dlssModel, file);
            config.fsrVersion = named(properties, FSR_VERSION, config.fsrVersion, file);
            config.fsr4 = flag(properties, FSR4, config.fsr4, file);
            config.dlssSharpness = clamped(properties, DLSS_SHARPNESS, 0, 100, config.dlssSharpness, file);
            config.dlssObjectMotion = named(properties, DLSS_OBJECT_MOTION, config.dlssObjectMotion, file);
            config.dlssMipBias = clamped(properties, DLSS_MIP_BIAS, -UpscaleSettings.MIP_BIAS_RANGE,
                    UpscaleSettings.MIP_BIAS_RANGE, config.dlssMipBias, file);
            config.dlssPackTaa = flag(properties, DLSS_PACK_TAA, config.dlssPackTaa, file);
            config.dlssFullResPost = flag(properties, DLSS_FULL_RES_POST, config.dlssFullResPost, file);
            config.dlssExtensions = Stream.of(properties.getProperty(DLSS_EXTENSIONS, "").split(","))
                    .filter(name -> VULKAN_EXTENSION.matcher(name).matches()).toList();
            config.frameGeneration = flag(properties, FRAME_GENERATION, config.frameGeneration, file);
            FrameGenerationMethod method = named(properties, FRAME_GENERATION_METHOD, config.frameGenerationMethod,
                    file);
            if (method != FrameGenerationMethod.OFF) config.frameGenerationMethod = method;
            config.frameGenerationFsrVersion = named(properties, FRAME_GENERATION_FSR_VERSION,
                    config.frameGenerationFsrVersion, file);
            config.frameGenerationMultiplier = clamped(properties, FRAME_GENERATION_MULTIPLIER,
                    FrameGenerationSettings.MIN_MULTIPLIER, FrameGenerationSettings.MAX_MULTIPLIER,
                    config.frameGenerationMultiplier, file);
            config.reflex = named(properties, REFLEX, config.reflex, file);
            config.streamlineStart = named(properties, FRAME_GENERATION_READY, config.streamlineStart, file);
            config.streamlineUse = new StreamlineUse(clamped(properties, STREAMLINE_LAUNCHES, Integer.MIN_VALUE,
                    Integer.MAX_VALUE, 0, file));
            config.frameGenerationInterfaceMask = flag(properties, FRAME_GENERATION_INTERFACE_MASK,
                    config.frameGenerationInterfaceMask, file);
            config.terrainFaceCulling = flag(properties, TERRAIN_FACE_CULLING, config.terrainFaceCulling, file);
            config.shadowTerrainCulling =
                    flag(properties, SHADOW_TERRAIN_CULLING, config.shadowTerrainCulling, file);
            config.terrainDepthFirst = named(properties, TERRAIN_DEPTH_FIRST, config.terrainDepthFirst, file);
            config.hiddenTerrainCulling = flag(properties, HIDDEN_TERRAIN_CULLING, config.hiddenTerrainCulling, file);
            config.fastChunkLoading = flag(properties, FAST_CHUNK_LOADING, config.fastChunkLoading, file);
            config.shaderCacheMegabytes = clamped(properties, SHADER_CACHE_MEGABYTES, 0, MAX_SHADER_CACHE_MEGABYTES,
                    config.shaderCacheMegabytes, file);
            config.flywheelInstancing = flag(properties, FLYWHEEL_INSTANCING, config.flywheelInstancing, file);
            config.flywheelChains = flag(properties, FLYWHEEL_CHAINS, config.flywheelChains, file);
            config.flywheelBlockEntities = flag(properties, FLYWHEEL_BLOCK_ENTITIES, config.flywheelBlockEntities,
                    file);
            config.flywheelCulling = flag(properties, FLYWHEEL_CULLING, config.flywheelCulling, file);
            config.flywheelPreload = flag(properties, FLYWHEEL_PRELOAD, config.flywheelPreload, file);
            config.createShadows = named(properties, CREATE_SHADOWS, config.createShadows, file);
            config.createShadowDistance = clamped(properties, CREATE_SHADOW_DISTANCE, 0, MAX_CREATE_SHADOW_DISTANCE,
                    config.createShadowDistance, file);
            config.frameGenerationMost = clamped(properties, FRAME_GENERATION_MOST,
                    FrameGenerationSettings.MIN_MULTIPLIER, FrameGenerationSettings.MAX_MULTIPLIER,
                    config.frameGenerationMost, file);
        }
        return config;
    }

    /** A saved whole number held to {@code min} to {@code max}; {@code fallback} when unset or unreadable. */
    private static int clamped(Properties properties, String key, int min, int max, int fallback, Path file) {
        String value = properties.getProperty(key);
        if (value == null) return fallback;
        try {
            return Math.clamp(Integer.parseInt(value.trim()), min, max);
        } catch (NumberFormatException invalid) {
            ChimeraMod.LOGGER.warn("[chimera] {}: {}={} is not a number; using {}", file, key, value, fallback);
            return fallback;
        }
    }

    /** A saved enum value by name; {@code fallback} when unset or unknown. */
    private static <E extends Enum<E>> E named(Properties properties, String key, E fallback, Path file) {
        String value = properties.getProperty(key);
        if (value == null) return fallback;
        try {
            return Enum.valueOf(fallback.getDeclaringClass(), value.trim());
        } catch (IllegalArgumentException invalid) {
            ChimeraMod.LOGGER.warn("[chimera] {}: {}={} is not known; using {}", file, key, value, fallback);
            return fallback;
        }
    }

    /** A saved true or false; {@code fallback} when unset or neither. */
    private static boolean flag(Properties properties, String key, boolean fallback, Path file) {
        String value = properties.getProperty(key);
        if (value == null) return fallback;
        String trimmed = value.trim();
        if (trimmed.equalsIgnoreCase("true") || trimmed.equalsIgnoreCase("false")) return Boolean.parseBoolean(trimmed);
        ChimeraMod.LOGGER.warn("[chimera] {}: {}={} is not true or false; using {}", file, key, value, fallback);
        return fallback;
    }

    public Optional<String> shaderPack() {
        return Optional.ofNullable(shaderPack);
    }

    public boolean shadersEnabled() {
        return enableShaders;
    }

    /** Max Shadow Distance in chunks, used when the pack sets none; 0 means no shadow pass, as in Iris. */
    public int maxShadowRenderDistance() {
        return maxShadowRenderDistance;
    }

    /** The colour space the finished world image is converted to (IrisVideoSettings.colorSpace). */
    public ColorSpace colorSpace() {
        return colorSpace;
    }

    /** How the world is scaled up to the screen. */
    public Upscaling upscaling() {
        return upscaling;
    }

    /** Everything the upscaler reads; the keys named for DLSS serve every method. */
    public UpscaleSettings upscale() {
        return new UpscaleSettings(upscaling, dlssMode, dlssModel, fsrVersion, dlssSharpness, dlssObjectMotion,
                dlssMipBias, dlssPackTaa, dlssFullResPost);
    }

    public synchronized void setSelection(String pack, boolean enabled) {
        this.shaderPack = pack == null || pack.isBlank() ? null : pack;
        this.enableShaders = enabled;
        save();
    }

    public synchronized void setMaxShadowRenderDistance(int chunks) {
        this.maxShadowRenderDistance = Math.clamp(chunks, 0, MAX_SHADOW_RENDER_DISTANCE);
        save();
    }

    public synchronized void setColorSpace(ColorSpace space) {
        this.colorSpace = space == null ? ColorSpace.SRGB : space;
        save();
    }

    public synchronized void setUpscaling(Upscaling method) {
        this.upscaling = method == null ? Upscaling.OFF : method;
        save();
    }

    public synchronized void setDlssMode(UpscaleMode mode) {
        this.dlssMode = mode == null ? UpscaleSettings.DEFAULT.mode() : mode;
        save();
    }

    public synchronized void setDlssModel(Ngx.Preset model) {
        this.dlssModel = model == null ? UpscaleSettings.DEFAULT.model() : model;
        save();
    }

    public synchronized void setFsrVersion(FsrVersion version) {
        this.fsrVersion = version == null ? UpscaleSettings.DEFAULT.fsrVersion() : version;
        save();
    }

    /**
     * Whether a Radeon's device is made for FSR 4 and FSR 4 may run; false only where the player wrote it in the file,
     * against a driver that takes what FSR 4 needs and fails later.
     */
    public boolean fsr4() {
        return fsr4;
    }

    public synchronized void setDlssSharpness(int percent) {
        this.dlssSharpness = Math.clamp(percent, 0, 100);
        save();
    }

    public synchronized void setDlssObjectMotion(ObjectMotion motion) {
        this.dlssObjectMotion = motion == null ? UpscaleSettings.DEFAULT.objectMotion() : motion;
        save();
    }

    /** The offset to the mip bias in quarter levels, held to {@link UpscaleSettings#MIP_BIAS_RANGE} either way. */
    public synchronized void setDlssMipBias(int quarters) {
        this.dlssMipBias = Math.clamp(quarters, -UpscaleSettings.MIP_BIAS_RANGE, UpscaleSettings.MIP_BIAS_RANGE);
        save();
    }

    public synchronized void setDlssPackTaa(boolean changes) {
        this.dlssPackTaa = changes;
        save();
    }

    public synchronized void setDlssFullResPost(boolean full) {
        this.dlssFullResPost = full;
        save();
    }

    /** The Vulkan extensions DLSS has asked for besides those it is known to; empty with every DLSS so far. */
    public List<String> dlssExtensions() {
        return dlssExtensions;
    }

    /** Has the next launch ask for {@code names} too. */
    public synchronized void rememberDlssExtensions(List<String> names) {
        List<String> all = Stream.concat(dlssExtensions.stream(), names.stream()).distinct().toList();
        if (all.equals(dlssExtensions)) return;
        this.dlssExtensions = all;
        save();
    }

    public FrameGenerationSettings frameGeneration() {
        return new FrameGenerationSettings(frameGeneration ? frameGenerationMethod : FrameGenerationMethod.OFF,
                frameGenerationMultiplier, frameGenerationFsrVersion, reflex);
    }

    /** Off keeps the method for next time. */
    public synchronized void setFrameGeneration(FrameGenerationMethod method) {
        this.frameGeneration = method != null && method != FrameGenerationMethod.OFF;
        if (frameGeneration) this.frameGenerationMethod = method;
        usingStreamline();
        save();
    }

    /** Keeps Streamline ready from here for who turns on what needs it. */
    private void usingStreamline() {
        if (frameGeneration().usesStreamline()) this.streamlineUse = StreamlineUse.NOW;
    }

    public synchronized void setFrameGenerationFsrVersion(FsrVersion version) {
        this.frameGenerationFsrVersion = version == null ? FrameGenerationSettings.DEFAULT.fsrVersion() : version;
        save();
    }

    /** The frames shown for each drawn one, held to FrameGenerationSettings' range. */
    public synchronized void setFrameGenerationMultiplier(int multiplier) {
        this.frameGenerationMultiplier = Math.clamp(multiplier, FrameGenerationSettings.MIN_MULTIPLIER,
                FrameGenerationSettings.MAX_MULTIPLIER);
        save();
    }

    /** Whether Frame Generation is told where the interface is; read each frame. */
    public boolean frameGenerationInterfaceMask() {
        return frameGenerationInterfaceMask;
    }

    public synchronized void setFrameGenerationInterfaceMask(boolean on) {
        this.frameGenerationInterfaceMask = on;
        save();
    }

    public boolean terrainFaceCulling() {
        return terrainFaceCulling;
    }

    public synchronized void setTerrainFaceCulling(boolean on) {
        terrainFaceCulling = on;
        save();
    }

    /** Whether the shadow pass leaves out terrain that shades nothing in view, and faces turned from the light. */
    public boolean shadowTerrainCulling() {
        return shadowTerrainCulling;
    }

    public synchronized void setShadowTerrainCulling(boolean on) {
        shadowTerrainCulling = on;
        save();
    }

    public TerrainDepthFirst terrainDepthFirst() {
        return terrainDepthFirst;
    }

    public synchronized void setTerrainDepthFirst(TerrainDepthFirst when) {
        terrainDepthFirst = when;
        save();
    }

    /** Whether opaque terrain that other terrain hides is left undrawn. */
    public boolean hiddenTerrainCulling() {
        return hiddenTerrainCulling;
    }

    public synchronized void setHiddenTerrainCulling(boolean on) {
        hiddenTerrainCulling = on;
        save();
    }

    /** Whether time alone, not VulkanMod's counts, limits the chunk sections a frame builds and uploads. */
    public boolean fastChunkLoading() {
        return fastChunkLoading;
    }

    public synchronized void setFastChunkLoading(boolean on) {
        fastChunkLoading = on;
        save();
    }

    /** The most the compiled shaders kept on disk take up; 0 keeps none. */
    public int shaderCacheMegabytes() {
        return shaderCacheMegabytes;
    }

    public synchronized void setShaderCacheMegabytes(int megabytes) {
        shaderCacheMegabytes = Math.clamp(megabytes, 0, MAX_SHADER_CACHE_MEGABYTES);
        save();
    }

    /** Whether Create's moving parts draw as instances through Chimera's Flywheel backend. */
    public boolean flywheelInstancing() {
        return flywheelInstancing;
    }

    public synchronized void setFlywheelInstancing(boolean on) {
        this.flywheelInstancing = on;
        save();
    }

    /** Whether Create's chain conveyor chains draw as instances while instancing is on. */
    public boolean flywheelChains() {
        return flywheelChains;
    }

    public synchronized void setFlywheelChains(boolean on) {
        this.flywheelChains = on;
        save();
    }

    /** Whether chests, item frames and others of the game's own draw as instances while instancing is on. */
    public boolean flywheelBlockEntities() {
        return flywheelBlockEntities;
    }

    public synchronized void setFlywheelBlockEntities(boolean on) {
        this.flywheelBlockEntities = on;
        save();
    }

    /** Whether instances outside the view, and casters outside the shadow's reach, are culled on the GPU. */
    public boolean flywheelCulling() {
        return flywheelCulling;
    }

    public synchronized void setFlywheelCulling(boolean on) {
        this.flywheelCulling = on;
        save();
    }

    /** Whether a world or pack load waits for the programs of Create's parts. */
    public boolean flywheelPreload() {
        return flywheelPreload;
    }

    public synchronized void setFlywheelPreload(boolean on) {
        this.flywheelPreload = on;
        save();
    }

    /** Which of Create's instanced parts cast shadows under a pack. */
    public CreateShadows createShadows() {
        return createShadows;
    }

    public synchronized void setCreateShadows(CreateShadows casters) {
        this.createShadows = casters == null ? CreateShadows.PACK : casters;
        save();
    }

    /** How far away Create's instanced parts cast shadows, in blocks; 0 leaves it to the pack. */
    public int createShadowDistance() {
        return createShadowDistance;
    }

    public synchronized void setCreateShadowDistance(int blocks) {
        this.createShadowDistance = Math.clamp(blocks, 0, MAX_CREATE_SHADOW_DISTANCE);
        save();
    }

    /** The most frames the GPU last said it shows for each drawn one; NVIDIA's least until it has said. */
    public int frameGenerationMost() {
        return frameGenerationMost;
    }

    /** Keeps what the GPU said, for a settings page opened before Streamline has started. */
    public synchronized void rememberFrameGenerationMost(int most) {
        int held = Math.clamp(most, FrameGenerationSettings.MIN_MULTIPLIER, FrameGenerationSettings.MAX_MULTIPLIER);
        if (held == this.frameGenerationMost) return;
        this.frameGenerationMost = held;
        save();
    }

    public synchronized void setReflex(ReflexMode mode) {
        this.reflex = mode == null ? FrameGenerationSettings.DEFAULT.reflex() : mode;
        usingStreamline();
        save();
    }

    /** When Streamline starts with the game while DLSS Frame Generation and Reflex are off. */
    public StreamlineStart streamlineStart() {
        return streamlineStart;
    }

    public synchronized void setStreamlineStart(StreamlineStart when) {
        this.streamlineStart = when == null ? StreamlineStart.AUTO : when;
        save();
    }

    public StreamlineUse streamlineUse() {
        return streamlineUse;
    }

    /** Writes nothing where nothing changes, as this is told at every start. */
    public synchronized void setStreamlineUse(StreamlineUse use) {
        if (use.equals(this.streamlineUse)) return;
        this.streamlineUse = use;
        save();
    }

    /** Writes the file through a temporary sibling; a failed write is logged, never thrown. */
    private void save() {
        Properties properties = new Properties();
        properties.setProperty(SHADER_PACK, shaderPack == null ? "" : shaderPack);
        properties.setProperty(ENABLE_SHADERS, Boolean.toString(enableShaders));
        properties.setProperty(SHADOW_DISTANCE, Integer.toString(maxShadowRenderDistance));
        properties.setProperty(COLOR_SPACE, colorSpace.name());
        properties.setProperty(UPSCALING, upscaling.name());
        properties.setProperty(DLSS_MODE, dlssMode.name());
        properties.setProperty(DLSS_MODEL, dlssModel.name());
        properties.setProperty(FSR_VERSION, fsrVersion.name());
        // not a setting of the page's, so only who wrote it finds it
        if (!fsr4) properties.setProperty(FSR4, "false");
        properties.setProperty(DLSS_SHARPNESS, Integer.toString(dlssSharpness));
        properties.setProperty(DLSS_OBJECT_MOTION, dlssObjectMotion.name());
        properties.setProperty(DLSS_MIP_BIAS, Integer.toString(dlssMipBias));
        properties.setProperty(DLSS_PACK_TAA, Boolean.toString(dlssPackTaa));
        properties.setProperty(DLSS_FULL_RES_POST, Boolean.toString(dlssFullResPost));
        if (!dlssExtensions.isEmpty()) properties.setProperty(DLSS_EXTENSIONS, String.join(",", dlssExtensions));
        properties.setProperty(FRAME_GENERATION, Boolean.toString(frameGeneration));
        properties.setProperty(FRAME_GENERATION_METHOD, frameGenerationMethod.name());
        properties.setProperty(FRAME_GENERATION_FSR_VERSION, frameGenerationFsrVersion.name());
        properties.setProperty(FRAME_GENERATION_MULTIPLIER, Integer.toString(frameGenerationMultiplier));
        properties.setProperty(REFLEX, reflex.name());
        properties.setProperty(FRAME_GENERATION_READY, streamlineStart.name());
        properties.setProperty(STREAMLINE_LAUNCHES, Integer.toString(streamlineUse.launches()));
        properties.setProperty(FRAME_GENERATION_MOST, Integer.toString(frameGenerationMost));
        properties.setProperty(FRAME_GENERATION_INTERFACE_MASK, Boolean.toString(frameGenerationInterfaceMask));
        properties.setProperty(TERRAIN_FACE_CULLING, Boolean.toString(terrainFaceCulling));
        properties.setProperty(SHADOW_TERRAIN_CULLING, Boolean.toString(shadowTerrainCulling));
        properties.setProperty(TERRAIN_DEPTH_FIRST, terrainDepthFirst.name());
        properties.setProperty(HIDDEN_TERRAIN_CULLING, Boolean.toString(hiddenTerrainCulling));
        properties.setProperty(FAST_CHUNK_LOADING, Boolean.toString(fastChunkLoading));
        properties.setProperty(SHADER_CACHE_MEGABYTES, Integer.toString(shaderCacheMegabytes));
        properties.setProperty(FLYWHEEL_INSTANCING, Boolean.toString(flywheelInstancing));
        properties.setProperty(FLYWHEEL_CHAINS, Boolean.toString(flywheelChains));
        properties.setProperty(FLYWHEEL_BLOCK_ENTITIES, Boolean.toString(flywheelBlockEntities));
        properties.setProperty(FLYWHEEL_CULLING, Boolean.toString(flywheelCulling));
        properties.setProperty(FLYWHEEL_PRELOAD, Boolean.toString(flywheelPreload));
        properties.setProperty(CREATE_SHADOWS, createShadows.name());
        properties.setProperty(CREATE_SHADOW_DISTANCE, Integer.toString(createShadowDistance));
        try {
            Files.createDirectories(file.getParent());
            Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
            try (OutputStream out = Files.newOutputStream(temporary)) {
                properties.store(out, "Chimera shader settings");
            }
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException failure) {
            ChimeraMod.LOGGER.warn("[chimera] cannot write {}", file, failure);
        }
    }
}
