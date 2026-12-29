// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.config;

import net.chimera.dlss.Ngx;
import net.chimera.fsr.Fsr;
import net.chimera.fsr.FsrVersion;
import net.chimera.framegen.FrameGenerationMethod;
import net.chimera.framegen.FrameGenerationSettings;
import net.chimera.framegen.GenerationStart;
import net.chimera.framegen.ReflexMode;
import net.chimera.upscale.UpscaleMode;
import net.chimera.upscale.UpscaleSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The shader selector's persisted state and Iris's rules for what a pack is. */
final class SelectorConfigTest {
    /** They go into the making of the game's device, so a file written by hand or by another PC names nothing else. */
    @Test
    void whatALaterDlssAsksForIsKept(@TempDir Path root) throws IOException {
        Path file = root.resolve("chimera.properties");
        ChimeraConfig config = ChimeraConfig.load(file);
        assertEquals(List.of(), config.dlssExtensions());
        config.rememberDlssExtensions(List.of());
        assertFalse(Files.exists(file), "nothing to write");
        config.rememberDlssExtensions(List.of("VK_NV_first"));
        config.rememberDlssExtensions(List.of("VK_NV_first", "VK_NV_second"));
        assertEquals(List.of("VK_NV_first", "VK_NV_second"), ChimeraConfig.load(file).dlssExtensions());
        Files.writeString(file, "dlssExtensions=VK_NV_first,,nonsense, VK_NV_spaced,VK_\n",
                StandardCharsets.ISO_8859_1);
        assertEquals(List.of("VK_NV_first"), ChimeraConfig.load(file).dlssExtensions());
    }

    @Test
    void upscalingRoundTrip(@TempDir Path root) throws IOException {
        Path file = root.resolve("config").resolve("chimera.properties");
        ChimeraConfig fresh = ChimeraConfig.load(file);
        assertEquals(Upscaling.OFF, fresh.upscaling(), "no upscaling until the player picks one");
        assertEquals(UpscaleSettings.DEFAULT, fresh.upscale(), "DLSS off, Auto mode and model");
        fresh.setSelection("BSL_v10.1.8.zip", true);
        fresh.setUpscaling(Upscaling.DLSS);
        fresh.setDlssMode(UpscaleMode.PERFORMANCE);
        fresh.setDlssModel(Ngx.Preset.K);
        fresh.setFsrVersion(FsrVersion.FSR3);
        fresh.setDlssSharpness(35);
        ChimeraConfig reread = ChimeraConfig.load(file);
        assertEquals(Upscaling.DLSS, reread.upscaling(), "the method survives a reload");
        assertEquals(settings(Upscaling.DLSS), reread.upscale(), "each method's settings");
        assertEquals("BSL_v10.1.8.zip", reread.shaderPack().orElse(""), "saving upscaling keeps the selection");
        String saved = Files.readString(file, StandardCharsets.ISO_8859_1);
        assertTrue(saved.contains("upscaling=DLSS") && saved.contains("dlssMode=PERFORMANCE")
                && saved.contains("dlssModel=K") && saved.contains("fsrVersion=FSR3")
                && saved.contains("dlssSharpness=35"), saved);
        reread.setUpscaling(Upscaling.OFF);
        assertEquals(settings(Upscaling.OFF), ChimeraConfig.load(file).upscale(),
                "off keeps the settings for next time");

        Files.writeString(file, "upscaling=XESS\ndlssMode=ULTRA\ndlssModel=Z\nfsrVersion=2\ndlssSharpness=sharp\n",
                StandardCharsets.ISO_8859_1);
        assertEquals(UpscaleSettings.DEFAULT, ChimeraConfig.load(file).upscale(), "unknown names read the defaults");
        Files.writeString(file, "dlssSharpness=250\n", StandardCharsets.ISO_8859_1);
        assertEquals(100, ChimeraConfig.load(file).upscale().sharpness(), "held to the slider");
    }

    /** A start that died with FSR 4 runs FSR 3.1 when the player turns it on again, or it would die again. */
    @Test
    void aCrashOfFsr4LeavesFsr3ForTheNextTry(@TempDir Path root) {
        Path file = root.resolve("chimera.properties");
        for (String ran : List.of("4.1.2", "3.1.6", "")) {
            ChimeraConfig config = ChimeraConfig.load(file);
            config.setUpscaling(Upscaling.FSR);
            config.setFsrVersion(FsrVersion.AUTO);
            boolean fsr4 = ran.contains("4");
            assertEquals(fsr4, Fsr.standDown(config, ran).contains("FSR 4"), ran);
            UpscaleSettings next = ChimeraConfig.load(file).upscale();
            assertEquals(Upscaling.OFF, next.method(), ran);
            assertEquals(fsr4 ? FsrVersion.FSR3 : FsrVersion.AUTO, next.fsrVersion(), ran);
        }
    }

    /** A way out for a driver that fails later, for who wrote it into the file: it is kept there, and nobody else's. */
    @Test
    void fsr4IsTurnedOffInTheFileAlone(@TempDir Path root) throws IOException {
        Path file = root.resolve("chimera.properties");
        ChimeraConfig fresh = ChimeraConfig.load(file);
        assertTrue(fresh.fsr4());
        fresh.setFsrVersion(FsrVersion.FSR4);
        assertFalse(Files.readString(file, StandardCharsets.ISO_8859_1).contains("fsr4="));
        Files.writeString(file, "fsr4=false\n", StandardCharsets.ISO_8859_1);
        ChimeraConfig written = ChimeraConfig.load(file);
        assertFalse(written.fsr4());
        written.setFsrVersion(FsrVersion.AUTO);
        assertFalse(ChimeraConfig.load(file).fsr4(), "kept through a save");
        Files.writeString(file, "fsr4=no\n", StandardCharsets.ISO_8859_1);
        assertTrue(ChimeraConfig.load(file).fsr4(), "neither true nor false reads the default");
    }

    private static UpscaleSettings settings(Upscaling method) {
        return new UpscaleSettings(method, UpscaleMode.PERFORMANCE, Ngx.Preset.K, FsrVersion.FSR3, 35,
                UpscaleSettings.DEFAULT.objectMotion(), 0, true, false);
    }

    @Test
    void hiddenTerrainCullingStartsOnAndIsKept(@TempDir Path root) throws IOException {
        Path file = root.resolve("chimera.properties");
        ChimeraConfig config = ChimeraConfig.load(file);
        assertTrue(config.hiddenTerrainCulling());
        config.setHiddenTerrainCulling(false);
        assertFalse(ChimeraConfig.load(file).hiddenTerrainCulling());
    }

    @Test
    void terrainCullingOptionsDefaultOnAndPersistIndependently(@TempDir Path root) throws IOException {
        Path file = root.resolve("chimera.properties");
        assertTrue(ChimeraConfig.load(file).terrainFaceCulling());
        Files.writeString(file, "enableShaders=false\n");
        ChimeraConfig config = ChimeraConfig.load(file);
        assertTrue(config.terrainFaceCulling(), "existing settings without the switch");
        config.setTerrainFaceCulling(false);
        assertFalse(ChimeraConfig.load(file).terrainFaceCulling());
        assertTrue(ChimeraConfig.load(file).shadowTerrainCulling());
        config.setShadowTerrainCulling(false);
        assertFalse(ChimeraConfig.load(file).shadowTerrainCulling());
        config.setTerrainFaceCulling(true);
        assertTrue(ChimeraConfig.load(file).terrainFaceCulling());
    }

    @Test
    void terrainDepthFirstStartsOnAutoAndIsKept(@TempDir Path root) throws IOException {
        Path file = root.resolve("chimera.properties");
        ChimeraConfig fresh = ChimeraConfig.load(file);
        assertEquals(TerrainDepthFirst.AUTO, fresh.terrainDepthFirst());
        fresh.setTerrainDepthFirst(TerrainDepthFirst.OFF);
        assertEquals(TerrainDepthFirst.OFF, ChimeraConfig.load(file).terrainDepthFirst());
    }

    @Test
    void fastChunkLoadingStartsOnAndIsKept(@TempDir Path root) throws IOException {
        Path file = root.resolve("chimera.properties");
        ChimeraConfig fresh = ChimeraConfig.load(file);
        assertTrue(fresh.fastChunkLoading());
        fresh.setFastChunkLoading(false);
        assertFalse(ChimeraConfig.load(file).fastChunkLoading());
    }

    @Test
    void shaderCacheSizeIsKeptWithinTheSlider(@TempDir Path root) throws IOException {
        Path file = root.resolve("chimera.properties");
        ChimeraConfig fresh = ChimeraConfig.load(file);
        assertEquals(256, fresh.shaderCacheMegabytes());
        fresh.setShaderCacheMegabytes(0);
        assertEquals(0, ChimeraConfig.load(file).shaderCacheMegabytes(), "off survives a restart");
        Files.writeString(file, "shaderCacheMegabytes=90000\n", StandardCharsets.ISO_8859_1);
        assertEquals(ChimeraConfig.MAX_SHADER_CACHE_MEGABYTES, ChimeraConfig.load(file).shaderCacheMegabytes());
    }

    @Test
    void flywheelInstancingStartsOnAndIsKept(@TempDir Path root) throws IOException {
        Path file = root.resolve("config").resolve("chimera.properties");
        ChimeraConfig fresh = ChimeraConfig.load(file);
        assertTrue(fresh.flywheelInstancing(), "on until the player turns it off");
        fresh.setFlywheelInstancing(false);
        assertFalse(ChimeraConfig.load(file).flywheelInstancing());
    }

    @Test
    void flywheelChainsStartOnAndAreKept(@TempDir Path root) throws IOException {
        Path file = root.resolve("config").resolve("chimera.properties");
        ChimeraConfig fresh = ChimeraConfig.load(file);
        assertTrue(fresh.flywheelChains(), "on wherever instancing is");
        fresh.setFlywheelChains(false);
        assertFalse(ChimeraConfig.load(file).flywheelChains());
    }

    @Test
    void flywheelBlockEntitiesStartOnAndAreKept(@TempDir Path root) throws IOException {
        Path file = root.resolve("config").resolve("chimera.properties");
        ChimeraConfig fresh = ChimeraConfig.load(file);
        assertTrue(fresh.flywheelBlockEntities());
        fresh.setFlywheelBlockEntities(false);
        assertFalse(ChimeraConfig.load(file).flywheelBlockEntities());
    }

    @Test
    void flywheelPreloadStartsOnAndIsKept(@TempDir Path root) throws IOException {
        Path file = root.resolve("config").resolve("chimera.properties");
        ChimeraConfig fresh = ChimeraConfig.load(file);
        assertTrue(fresh.flywheelPreload());
        fresh.setFlywheelPreload(false);
        assertFalse(ChimeraConfig.load(file).flywheelPreload());
    }

    @Test
    void flywheelCullingStartsOnAndIsKept(@TempDir Path root) throws IOException {
        Path file = root.resolve("config").resolve("chimera.properties");
        ChimeraConfig fresh = ChimeraConfig.load(file);
        assertTrue(fresh.flywheelCulling());
        fresh.setFlywheelCulling(false);
        assertFalse(ChimeraConfig.load(file).flywheelCulling());
    }

    @Test
    void createShadowsFollowThePackUntilSetAndAreKept(@TempDir Path root) throws IOException {
        Path file = root.resolve("config").resolve("chimera.properties");
        ChimeraConfig fresh = ChimeraConfig.load(file);
        assertEquals(CreateShadows.PACK, fresh.createShadows());
        assertEquals(0, fresh.createShadowDistance(), "0 is the pack's own distance");
        fresh.setCreateShadows(CreateShadows.CONTRAPTIONS);
        fresh.setCreateShadowDistance(64);
        ChimeraConfig kept = ChimeraConfig.load(file);
        assertEquals(CreateShadows.CONTRAPTIONS, kept.createShadows());
        assertEquals(64, kept.createShadowDistance());
        Files.writeString(file, "createShadows=SOME\ncreateShadowDistance=9000\n", StandardCharsets.ISO_8859_1);
        ChimeraConfig edited = ChimeraConfig.load(file);
        assertEquals(CreateShadows.PACK, edited.createShadows());
        assertEquals(ChimeraConfig.MAX_CREATE_SHADOW_DISTANCE, edited.createShadowDistance());
    }

    @Test
    void advancedDlssRoundTrip(@TempDir Path root) throws IOException {
        Path file = root.resolve("config").resolve("chimera.properties");
        ChimeraConfig fresh = ChimeraConfig.load(file);
        fresh.setDlssObjectMotion(ObjectMotion.ENTITIES);
        fresh.setDlssMipBias(-3);
        fresh.setDlssPackTaa(false);
        fresh.setDlssFullResPost(true);
        UpscaleSettings reread = ChimeraConfig.load(file).upscale();
        assertTrue(reread.fullResPost(), "post effects at window size");
        assertEquals(ObjectMotion.ENTITIES, reread.objectMotion());
        assertEquals(-3, reread.mipBias(), "a negative offset");
        assertFalse(reread.packTaa());
        String saved = Files.readString(file, StandardCharsets.ISO_8859_1);
        assertTrue(saved.contains("dlssObjectMotion=ENTITIES") && saved.contains("dlssMipBias=-3")
                && saved.contains("dlssPackTaa=false"), saved);
        fresh.setDlssMipBias(9);
        assertEquals(UpscaleSettings.MIP_BIAS_RANGE, ChimeraConfig.load(file).upscale().mipBias(),
                "held to the slider");

        Files.writeString(file, "dlssObjectMotion=SOME\ndlssMipBias=-9\ndlssPackTaa=no\n",
                StandardCharsets.ISO_8859_1);
        UpscaleSettings odd = ChimeraConfig.load(file).upscale();
        assertEquals(ObjectMotion.ALL, odd.objectMotion(), "an unknown name reads the default");
        assertEquals(-UpscaleSettings.MIP_BIAS_RANGE, odd.mipBias(), "held to the slider");
        assertTrue(odd.packTaa(), "neither true nor false reads the default");
    }

    @Test
    void frameGenerationRoundTrip(@TempDir Path root) throws IOException {
        Path file = root.resolve("config").resolve("chimera.properties");
        ChimeraConfig fresh = ChimeraConfig.load(file);
        assertEquals(FrameGenerationSettings.DEFAULT, fresh.frameGeneration(), "off until picked");
        fresh.setFrameGeneration(FrameGenerationMethod.DLSS);
        fresh.setFrameGenerationMultiplier(4);
        fresh.setReflex(ReflexMode.BOOST);
        assertEquals(new FrameGenerationSettings(true, 4, ReflexMode.BOOST),
                ChimeraConfig.load(file).frameGeneration());
        fresh.setFrameGenerationMultiplier(40);
        assertEquals(FrameGenerationSettings.MAX_MULTIPLIER, ChimeraConfig.load(file).frameGeneration().multiplier());
        assertEquals(FrameGenerationSettings.MIN_MULTIPLIER, fresh.frameGenerationMost(), "until the GPU has said");
        fresh.rememberFrameGenerationMost(6);
        assertEquals(6, ChimeraConfig.load(file).frameGenerationMost(), "kept for the next session's settings");

        Files.writeString(file, "frameGeneration=yes\nframeGenerationMultiplier=1\nreflex=FAST\n",
                StandardCharsets.ISO_8859_1);
        FrameGenerationSettings odd = ChimeraConfig.load(file).frameGeneration();
        assertFalse(odd.enabled(), "neither true nor false reads the default");
        assertEquals(FrameGenerationSettings.MIN_MULTIPLIER, odd.multiplier(), "held to the least");
        assertEquals(ReflexMode.OFF, odd.reflex(), "an unknown name reads the default");
    }

    /** A file from before AMD's method has no name for one: it still means NVIDIA's, through a load and a save. */
    @Test
    void frameGenerationSavedBeforeTheMethodsStaysAsItWas(@TempDir Path root) throws IOException {
        Path file = root.resolve("chimera.properties");
        for (boolean on : new boolean[] {true, false}) {
            for (int multiplier = FrameGenerationSettings.MIN_MULTIPLIER;
                    multiplier <= FrameGenerationSettings.MAX_MULTIPLIER; multiplier++) {
                for (ReflexMode reflex : ReflexMode.values()) {
                    List<String> before = List.of("frameGeneration=" + on,
                            "frameGenerationMultiplier=" + multiplier, "reflex=" + reflex);
                    Files.write(file, before, StandardCharsets.ISO_8859_1);
                    FrameGenerationSettings expected = new FrameGenerationSettings(on, multiplier, reflex);
                    ChimeraConfig old = ChimeraConfig.load(file);
                    assertEquals(expected, old.frameGeneration(), "loaded from " + before);
                    assertEquals(on || reflex != ReflexMode.OFF, startsStreamline(old), "as it was before Auto");
                    old.setFastChunkLoading(true);
                    assertEquals(expected, ChimeraConfig.load(file).frameGeneration(), "saved from " + before);
                    assertTrue(Files.readAllLines(file, StandardCharsets.ISO_8859_1).containsAll(before),
                            "an older Chimera reads the same: " + before);
                }
            }
        }
    }

    /** As with upscaling, but AMD's swapchain also runs where nothing generates, so a crash isn't laid to FSR 4. */
    @Test
    void aCrashOfFsr4sGeneratorLeavesFsr3ForTheNextTry(@TempDir Path root) {
        Path file = root.resolve("chimera.properties");
        for (String ran : List.of("generator 4.0.2", "generator 3.1.6", "the device",
                "swapchain 4.0.0")) {
            ChimeraConfig config = ChimeraConfig.load(file);
            config.setFrameGeneration(FrameGenerationMethod.FSR);
            config.setFrameGenerationFsrVersion(FsrVersion.AUTO);
            GenerationStart.standDown(config, FrameGenerationMethod.FSR, ran);
            FrameGenerationSettings next = ChimeraConfig.load(file).frameGeneration();
            assertEquals(FrameGenerationMethod.OFF, next.method(), ran);
            assertEquals(ran.equals("generator 4.0.2") ? FsrVersion.FSR3 : FsrVersion.AUTO, next.fsrVersion(), ran);
        }
    }

    /** AMD's method leaves Reflex unused but saved, and turned off it asks for nothing. */
    @Test
    void amdsFrameGenerationKeepsTheReflexMode(@TempDir Path root) {
        Path file = root.resolve("chimera.properties");
        ChimeraConfig config = ChimeraConfig.load(file);
        config.setReflex(ReflexMode.BOOST);
        config.setFrameGenerationMultiplier(4);
        config.setFrameGeneration(FrameGenerationMethod.FSR);
        config.setFrameGenerationFsrVersion(FsrVersion.FSR3);
        FrameGenerationSettings amd = ChimeraConfig.load(file).frameGeneration();
        assertEquals(new FrameGenerationSettings(FrameGenerationMethod.FSR, 4, FsrVersion.FSR3, ReflexMode.BOOST),
                amd);
        assertFalse(startsStreamline(config), "NVIDIA's libraries stay out");
        config.setFrameGeneration(FrameGenerationMethod.OFF);
        FrameGenerationSettings off = ChimeraConfig.load(file).frameGeneration();
        assertEquals(FrameGenerationMethod.OFF, off.method(), "no queues are asked for either");
        assertEquals(ReflexMode.BOOST, off.reflex());
        assertTrue(startsStreamline(config), "Reflex runs alone again");
        config.setFrameGeneration(FrameGenerationMethod.DLSS);
        assertEquals(new FrameGenerationSettings(FrameGenerationMethod.DLSS, 4, FsrVersion.FSR3, ReflexMode.BOOST),
                ChimeraConfig.load(file).frameGeneration());
    }

    private static boolean startsStreamline(ChimeraConfig config) {
        return config.streamlineUse().starts(config.frameGeneration(), config.streamlineStart());
    }

    @Test
    void configRoundTrip(@TempDir Path root) {
        Path file = root.resolve("config").resolve("chimera.properties");
        ChimeraConfig fresh = ChimeraConfig.load(file);
        assertTrue(fresh.shaderPack().isEmpty() && !fresh.shadersEnabled(), "a missing file is no pack, shaders off");
        fresh.setSelection("BSL_v10.1.8.zip", true);
        ChimeraConfig reread = ChimeraConfig.load(file);
        assertTrue(reread.shaderPack().orElse("").equals("BSL_v10.1.8.zip") && reread.shadersEnabled(),
                "selection survives a reload");
        reread.setSelection("BSL_v10.1.8.zip", false);
        assertTrue(!ChimeraConfig.load(file).shadersEnabled()
                        && ChimeraConfig.load(file).shaderPack().isPresent(),
                "turning shaders off keeps the pack name, as Iris does");
    }

    @Test
    void videoSettingsRoundTrip(@TempDir Path root) throws IOException {
        Path file = root.resolve("config").resolve("chimera.properties");
        ChimeraConfig fresh = ChimeraConfig.load(file);
        assertEquals(32, fresh.maxShadowRenderDistance(), "Iris's default distance");
        assertEquals(ColorSpace.SRGB, fresh.colorSpace(), "Iris's default colour space");
        fresh.setSelection("BSL_v10.1.8.zip", true);
        fresh.setMaxShadowRenderDistance(12);
        fresh.setColorSpace(ColorSpace.DISPLAY_P3);
        ChimeraConfig reread = ChimeraConfig.load(file);
        assertEquals(12, reread.maxShadowRenderDistance(), "the distance survives a reload");
        assertEquals(ColorSpace.DISPLAY_P3, reread.colorSpace(), "the colour space survives a reload");
        assertEquals("BSL_v10.1.8.zip", reread.shaderPack().orElse(""), "saving a setting keeps the selection");
        assertTrue(reread.shadersEnabled(), "saving a setting keeps shaders on");
        String saved = Files.readString(file, StandardCharsets.ISO_8859_1);
        assertTrue(saved.contains("maxShadowRenderDistance=12"), "Iris's key: " + saved);
        assertTrue(saved.contains("colorSpace=DISPLAY_P3"), "Iris's key and name: " + saved);
        reread.setMaxShadowRenderDistance(40);
        assertEquals(32, reread.maxShadowRenderDistance(), "a set distance keeps to the slider");

        Files.writeString(file, "maxShadowRenderDistance=64\ncolorSpace=WIDE\n", StandardCharsets.ISO_8859_1);
        ChimeraConfig odd = ChimeraConfig.load(file);
        assertEquals(32, odd.maxShadowRenderDistance(), "an out-of-range distance keeps to the slider");
        assertEquals(ColorSpace.SRGB, odd.colorSpace(), "an unknown colour space reads sRGB");
        Files.writeString(file, "maxShadowRenderDistance=far\n", StandardCharsets.ISO_8859_1);
        assertEquals(32, ChimeraConfig.load(file).maxShadowRenderDistance(), "an unreadable distance reads 32");
    }

    @Test
    void packRules(@TempDir Path root) throws IOException {
        Path packs = Files.createDirectories(root.resolve("shaderpacks"));
        Files.createDirectories(packs.resolve("Folder Pack").resolve("shaders"));
        Files.createDirectories(packs.resolve("NotAPack"));
        Files.writeString(packs.resolve("Zip Pack.zip"), "zip", StandardCharsets.UTF_8);
        Files.writeString(packs.resolve("notes.txt"), "text", StandardCharsets.UTF_8);
        assertTrue(ShaderpackDirectory.list(packs).equals(List.of("Folder Pack", "Zip Pack.zip")),
                "list: " + ShaderpackDirectory.list(packs));
        assertTrue(ShaderpackDirectory.resolve(packs, "Zip Pack.zip").isPresent(), "a zip resolves by name");
        assertTrue(ShaderpackDirectory.resolve(packs, "NotAPack").isEmpty(), "a folder without shaders/ is no pack");
        assertTrue(ShaderpackDirectory.resolve(packs, "../shaderpacks/Zip Pack.zip").isEmpty(),
                "a name may not leave the folder");

        Path dropped = Files.createDirectories(root.resolve("Dropped").resolve("shaders"));
        Files.writeString(dropped.resolve("final.fsh"), "void main() {}", StandardCharsets.UTF_8);
        ShaderpackDirectory.copyInto(packs, dropped.getParent());
        assertTrue(Files.isRegularFile(packs.resolve("Dropped").resolve("shaders").resolve("final.fsh")),
                "a dropped folder pack is copied whole");
        // Iris refuses to overwrite a pack already in the folder
        assertThrows(FileAlreadyExistsException.class, () -> ShaderpackDirectory.copyInto(packs, dropped.getParent()),
                "a second copy overwrote the pack");
    }
}
