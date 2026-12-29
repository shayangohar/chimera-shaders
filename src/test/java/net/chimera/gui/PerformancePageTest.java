// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.chimera.config.ObjectMotion;
import net.chimera.config.Upscaling;
import net.chimera.dlss.Ngx;
import net.chimera.framegen.FrameGenerationMethod;
import net.chimera.framegen.FrameGenerationSettings;
import net.chimera.framegen.ReflexMode;
import net.chimera.fsr.FsrVersion;
import net.chimera.shaderpack.DlssPackOverrides;
import net.chimera.upscale.UpscaleMode;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The Performance page offers every method, mode and model, each with a name and a tooltip. */
final class PerformancePageTest {
    /** The page cycles through each enum in its order. */
    @Test
    void autoComesFirst() {
        assertEquals(UpscaleMode.AUTO, UpscaleMode.values()[0]);
        assertEquals(List.of(Ngx.Preset.AUTO, Ngx.Preset.K, Ngx.Preset.M, Ngx.Preset.L),
                List.of(Ngx.Preset.values()));
        assertEquals(FsrVersion.AUTO, FsrVersion.values()[0]);
    }

    /** The page shows the saved multiplier, and never more frames than the GPU makes. */
    @Test
    void theFrameMultiplierShowsWhatIsSaved() {
        FrameGenerationSettings four = new FrameGenerationSettings(true, 4, ReflexMode.ON);
        assertEquals(4, FrameGenerationOptions.frames(four, 6));
        assertEquals(2, FrameGenerationOptions.frames(four, 2), "a GPU that makes one frame");
    }

    /** Beside Frame Generation, which holds Reflex on, a saved Off shows as On; alone, Reflex shows as saved. */
    @Test
    void reflexShowsOnBesideFrameGeneration() {
        assertEquals(ReflexMode.ON, FrameGenerationOptions.reflex(ReflexMode.OFF, true));
        assertEquals(ReflexMode.BOOST, FrameGenerationOptions.reflex(ReflexMode.BOOST, true));
        assertEquals(ReflexMode.OFF, FrameGenerationOptions.reflex(ReflexMode.OFF, false));
        assertEquals(ReflexMode.ON, FrameGenerationOptions.reflex(ReflexMode.ON, false));
    }

    /** Until the GPU has said what it makes, a saved 4x stays on offer, so Off and back on doesn't lose it. */
    @Test
    void aSavedMultiplierStaysOnOfferUntilTheGpuHasSpoken() {
        FrameGenerationSettings four = new FrameGenerationSettings(true, 4, ReflexMode.ON);
        assertEquals(4, FrameGenerationOptions.most(false, 2, 2, four));
        assertEquals(2, FrameGenerationOptions.most(true, 2, 6, four), "the GPU makes one frame");
        assertEquals(6, FrameGenerationOptions.most(true, 6, 2, four));
        FrameGenerationSettings off = new FrameGenerationSettings(false, 2, ReflexMode.ON);
        assertEquals(2, FrameGenerationOptions.most(false, 2, 2, off));
        assertEquals(6, FrameGenerationOptions.most(false, 2, 6, off), "what the GPU said in an earlier session");
    }

    /** The Advanced page shows the mip bias offset in levels. */
    @Test
    void theMipBiasOffsetReadsInLevels() {
        assertEquals("-1.00", AdvancedPage.mipBiasText(-4).getString());
        assertEquals("+0.25", AdvancedPage.mipBiasText(1).getString());
    }

    @Test
    void theShaderCacheLimitReadsInMegabytes() {
        assertEquals("64 MB", PerformancePage.megabytesText(64).getString());
        assertEquals("1 GB", PerformancePage.megabytesText(1024).getString());
        assertEquals("OFF", PerformancePage.megabytesText(0).getString());
    }

    @Test
    void everyChoiceExplainsItself() throws IOException {
        JsonObject names = english();
        for (Upscaling method : Upscaling.values()) {
            String key = "options.chimera.upscaling." + lower(method);
            assertTrue(names.has(key) && names.has(key + ".tooltip"), key);
        }
        for (UpscaleMode mode : UpscaleMode.values()) {
            for (String method : List.of("dlss", "fsr")) {
                assertTrue(names.has("chimera." + method + ".mode." + lower(mode)), method + " " + lower(mode));
                assertTrue(names.has("options.chimera." + method + ".mode." + lower(mode) + ".tooltip"),
                        method + " " + lower(mode));
            }
        }
        for (Ngx.Preset model : Ngx.Preset.values()) {
            String key = "options.chimera.dlss.model." + lower(model);
            assertTrue(names.has(key) && names.has(key + ".tooltip"), key);
        }
        for (FsrVersion version : FsrVersion.values()) {
            String key = "options.chimera.fsr.version." + lower(version);
            assertTrue(names.has(key) && names.has(key + ".tooltip"), key);
        }
        for (ObjectMotion motion : ObjectMotion.values()) {
            String key = "options.chimera.dlss.objectMotion." + lower(motion);
            assertTrue(names.has(key) && names.has(key + ".tooltip"), key);
        }
        for (String key : List.of("options.chimera.page.advanced", "options.chimera.dlss.objectMotion",
                "options.chimera.dlss.mipBias", "options.chimera.dlss.mipBias.default",
                "options.chimera.dlss.mipBias.tooltip", "options.chimera.dlss.packTaa",
                "options.chimera.dlss.packTaa.tooltip", "options.chimera.flywheel",
                "options.chimera.flywheel.tooltip", "options.chimera.flywheel.block", "chimera.flywheel.stopped",
                "chimera.distantHorizons.stopped")) {
            assertTrue(names.has(key), key);
        }
        for (DlssPackOverrides.TaaState state : DlssPackOverrides.TaaState.values()) {
            String key = "options.chimera.dlss.pack." + lower(state);
            assertTrue(names.has(key), key);
        }
        for (String key : List.of("options.chimera.page.performance", "options.chimera.upscaling",
                "options.chimera.optimizations", "options.chimera.terrainFaceCulling",
                "options.chimera.terrainFaceCulling.tooltip",
                "options.chimera.shadowTerrainCulling", "options.chimera.shadowTerrainCulling.tooltip",
                "options.chimera.terrainDepthFirst", "options.chimera.terrainDepthFirst.tooltip",
                "options.chimera.terrainDepthFirst.off", "options.chimera.terrainDepthFirst.auto",
                "options.chimera.terrainDepthFirst.on",
                "options.chimera.hiddenTerrainCulling", "options.chimera.hiddenTerrainCulling.tooltip",
                "options.chimera.hiddenTerrainCulling.card", "options.chimera.hiddenTerrainCulling.indirect",
                "options.chimera.fastChunkLoading", "options.chimera.fastChunkLoading.tooltip",
                "options.chimera.dlss.mode.auto.now", "options.chimera.dlss.model.auto.fp8",
                "options.chimera.dlss.model.auto.older", "options.chimera.upscaling.failed",
                "options.chimera.dlss.mode", "options.chimera.fsr.mode", "options.chimera.dlss.sharpness",
                "options.chimera.dlss.sharpness.tooltip", "options.chimera.fsr.sharpness.tooltip",
                "options.chimera.renderScale.dlss", "options.chimera.renderScale.shaderPack")) {
            assertTrue(names.has(key), key);
        }
    }

    @Test
    void onlyAMethodThatCanRunIsOffered() {
        FrameGenerationMethod off = FrameGenerationMethod.OFF;
        FrameGenerationMethod dlss = FrameGenerationMethod.DLSS;
        FrameGenerationMethod fsr = FrameGenerationMethod.FSR;
        Map<FrameGenerationMethod, String> radeon = Map.of(dlss, "Needs an NVIDIA RTX 40 series card or newer.");
        assertArrayEquals(new FrameGenerationMethod[] {off, fsr},
                FrameGenerationOptions.choices(off, radeon::get, false));
        Map<FrameGenerationMethod, String> bare = Map.of(dlss, "Needs an RTX 40.", fsr, "Needs AMD's FSR libraries.");
        assertArrayEquals(new FrameGenerationMethod[] {off, fsr},
                FrameGenerationOptions.choices(off, bare::get, true), "the row below it downloads them");
        assertArrayEquals(new FrameGenerationMethod[] {off},
                FrameGenerationOptions.choices(off, bare::get, false));
        assertArrayEquals(new FrameGenerationMethod[] {off, dlss},
                FrameGenerationOptions.choices(dlss, bare::get, false), "a saved one still turns off");
    }

    /** DLSS Frame Generation saved on a card that can't run it, or on another machine, leaves VSync to the player. */
    @Test
    void vsyncIsLockedOnlyWhereDlssRuns() {
        assertTrue(VsyncLock.locks(FrameGenerationMethod.DLSS, null));
        assertFalse(VsyncLock.locks(FrameGenerationMethod.DLSS, "Needs an NVIDIA RTX 40 series card or newer."));
        assertFalse(VsyncLock.locks(FrameGenerationMethod.FSR, null));
        assertFalse(VsyncLock.locks(FrameGenerationMethod.OFF, null));
    }

    @Test
    void everyFrameGenerationChoiceExplainsItself() throws IOException {
        JsonObject names = english();
        String stem = "options.chimera.frameGeneration.";
        for (FrameGenerationMethod method : FrameGenerationMethod.values()) {
            assertTrue(names.has(stem + lower(method)) && names.has(stem + lower(method) + ".tooltip"), method.name());
        }
        for (FsrVersion version : FsrVersion.values()) {
            assertTrue(names.has(stem + "version." + lower(version) + ".tooltip"), version.name());
        }
        for (String key : List.of("multiplier", "multiplier.tooltip", "restart", "restart.more", "vsync", "pack",
                "hand", "interfaceMask", "interfaceMask.tooltip", "interfaceMask.fsr")) {
            assertTrue(names.has(stem + key), key);
        }
        assertTrue(names.has("options.chimera.reflex.waits"));
    }

    @Test
    void everythingKeptReadyExplainsItself() throws IOException {
        JsonObject names = english();
        String stem = "options.chimera.ready";
        for (FrameGenerationMethod method : FrameGenerationMethod.values()) {
            assertTrue(names.has(stem + ".frameGeneration." + lower(method) + ".tooltip"), method.name());
        }
        for (String key : List.of("", ".frameGeneration", ".now", ".restart", ".reflexOnly", ".inUse.dlss",
                ".inUse.fsr", ".inUse.reflex", ".hint")) {
            assertTrue(names.has(stem + key), key);
        }
        assertTrue(names.has("options.chimera.refused.retry") && names.has("options.chimera.refused.retry.saved"));
        assertTrue(names.get(stem + ".hint").getAsString().contains(names.get(stem).getAsString()),
                "it points to the block by its name");
    }

    /** Where only Reflex can use NVIDIA's part, the row says why Frame Generation can't, card or not. */
    @Test
    void whatIsReadyOnlyForReflexSaysWhy() throws IOException {
        FrameGenerationSettings off = FrameGenerationSettings.DEFAULT;
        for (String reason : List.of("Failed. Off until restart.", "Needs an NVIDIA RTX 40 series card or newer.")) {
            Component state = ReadyOptions.frameGenerationState(FrameGenerationMethod.DLSS, off, null, reason, true);
            assertEquals(List.of("options.chimera.ready.now", "options.chimera.ready.reflexOnly " + reason),
                    said(state));
        }
        String text = english().get("options.chimera.ready.reflexOnly").getAsString();
        assertTrue(text.endsWith("%s") && !text.contains("card"), text);
    }

    @Test
    void theRowForFrameGenerationSaysWhatTheNextStartDoes() {
        FrameGenerationSettings off = FrameGenerationSettings.DEFAULT;
        assertEquals(List.of("options.chimera.ready.now"), said(ReadyOptions.frameGenerationState(
                FrameGenerationMethod.FSR, off, null, null, true)));
        assertEquals(List.of("options.chimera.ready.restart"), said(ReadyOptions.frameGenerationState(
                FrameGenerationMethod.FSR, off, null, null, false)));
        assertEquals("Needs AMD's FSR libraries.", ReadyOptions.frameGenerationState(FrameGenerationMethod.FSR, off,
                "Needs AMD's FSR libraries.", "Needs AMD's FSR libraries.", false).getString());
        assertEquals(List.of("options.chimera.ready.inUse.reflex"), said(ReadyOptions.frameGenerationState(
                FrameGenerationMethod.FSR, new FrameGenerationSettings(false, 2, ReflexMode.ON), null, null, true)));
        assertEquals(List.of("options.chimera.ready.inUse.dlss"), said(ReadyOptions.frameGenerationState(
                FrameGenerationMethod.FSR, new FrameGenerationSettings(true, 2, ReflexMode.ON), null, null, false)));
        assertEquals(List.of("options.chimera.ready.now"), said(ReadyOptions.frameGenerationState(
                FrameGenerationMethod.DLSS, new FrameGenerationSettings(true, 2, ReflexMode.ON), null, null, true)));
    }

    /** Auto says why it doesn't run FSR 4 on a card made for it, as nothing else on the page would. */
    @Test
    void autoGivesItsReason() {
        assertNull(PerformancePage.autoState(null, false, null));
        assertEquals(List.of("options.chimera.fsr.version.auto.now 4.1.2"),
                said(PerformancePage.autoState("4.1.2", false, null)));
        assertEquals(List.of("options.chimera.fsr.version.auto.now.restart 3.1.6"),
                said(PerformancePage.autoState("3.1.6", true, null)));
        assertTrue(PerformancePage.autoState("3.1.6", false, "The driver refused.").getString()
                .endsWith(" The driver refused."));
        assertEquals("The driver refused.", PerformancePage.autoState(null, false, "The driver refused.").getString());
    }

    /** The keys of {@code text} and what fills them, in order. */
    private static List<String> said(Component text) {
        return Stream.concat(Stream.of(text), text.getSiblings().stream())
                .filter(part -> part.getContents() instanceof TranslatableContents)
                .map(part -> (TranslatableContents) part.getContents())
                .map(part -> part.getArgs().length == 0 ? part.getKey() : part.getKey() + " " + part.getArgs()[0])
                .toList();
    }

    /** Neither vendor's on offer, the row says why, a line each. */
    @Test
    void eachVendorsReasonHasItsLine() {
        Map<FrameGenerationMethod, String> bare = Map.of(FrameGenerationMethod.DLSS, "Needs an RTX 40.",
                FrameGenerationMethod.FSR, "Needs AMD's FSR libraries.");
        assertEquals("options.chimera.frameGeneration.dlss: Needs an RTX 40.\n"
                + "options.chimera.frameGeneration.fsr: Needs AMD's FSR libraries.",
                FrameGenerationOptions.reasons(bare::get).getString());
        assertEquals("options.chimera.frameGeneration.fsr: Needs AMD's FSR libraries.", FrameGenerationOptions.reasons(
                method -> method == FrameGenerationMethod.FSR ? bare.get(method) : null).getString());
        assertNull(FrameGenerationOptions.reasons(method -> null));
    }

    /** A good point, a bad one and a note each start a line, in their own colour. */
    @Test
    void everyPointHasItsColour() throws IOException {
        JsonObject names = english();
        int points = 0;
        for (String key : names.keySet()) {
            for (String line : names.get(key).getAsString().split("\n")) {
                if (!line.contains("[+]") && !line.contains("[-]") && !line.contains("[*]")) continue;
                assertTrue(line.matches("\u00a7(a\\[\\+]|c\\[-]|e\\[\\*])\u00a7r \\S.*[^.]"), key + ": " + line);
                points++;
            }
        }
        assertTrue(points > 0);
    }

    /** The download row and the licence screen build their keys from each source's stem. */
    @Test
    void everyDownloadExplainsItself() throws IOException {
        JsonObject names = english();
        for (String source : List.of("dlss", "frameGeneration", "fsr", "frameGeneration.fsr")) {
            for (String part : List.of("", ".tooltip", ".download", ".downloading", ".retry", ".failed", ".terms",
                    ".accept", ".read")) {
                String key = "options.chimera." + source + ".library" + part;
                assertTrue(names.has(key), key);
            }
        }
    }

    private static String lower(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }

    static JsonObject english() throws IOException {
        try (InputStream stream = PerformancePageTest.class.getResourceAsStream("/assets/chimera/lang/en_us.json")) {
            return JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }
}
