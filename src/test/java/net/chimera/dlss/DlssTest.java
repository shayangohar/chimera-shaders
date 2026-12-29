// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.chimera.config.Upscaling;
import net.chimera.upscale.UpscaleMode;
import net.chimera.upscale.UpscaleQuality;
import net.chimera.upscale.UpscaleSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.system.Platform;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The player's DLSS settings, the model hint and the DLSS library players put in chimera/dlss. */
final class DlssTest {
    /** NVSDK_NGX_DLSS_Hint_Render_Preset in nvsdk_ngx_defs.h. */
    @Test
    void eachModelIsNvidiasPreset() {
        assertEquals(0, Ngx.Preset.AUTO.value);
        assertEquals(11, Ngx.Preset.K.value);
        assertEquals(12, Ngx.Preset.L.value);
        assertEquals(13, Ngx.Preset.M.value);
    }

    /** NVSDK_NGX_Parameter_DLSS_Hint_Render_Preset_* in nvsdk_ngx_defs.h. */
    @Test
    void eachModeHasItsModelHint() {
        assertEquals("DLSS.Hint.Render.Preset.DLAA", DlssFeature.presetHint(UpscaleQuality.DLAA));
        assertEquals("DLSS.Hint.Render.Preset.Quality", DlssFeature.presetHint(UpscaleQuality.QUALITY));
        assertEquals("DLSS.Hint.Render.Preset.Balanced", DlssFeature.presetHint(UpscaleQuality.BALANCED));
        assertEquals("DLSS.Hint.Render.Preset.Performance", DlssFeature.presetHint(UpscaleQuality.PERFORMANCE));
        assertEquals("DLSS.Hint.Render.Preset.UltraPerformance",
                DlssFeature.presetHint(UpscaleQuality.ULTRA_PERFORMANCE));
    }

    @Test
    void theLibraryIsFoundByName(@TempDir Path folder) throws IOException {
        assertFalse(Dlss.hasLibrary(folder));
        Files.createFile(folder.resolve("readme.txt"));
        assertFalse(Dlss.hasLibrary(folder));
        Files.createFile(folder.resolve(Platform.get() == Platform.LINUX
                ? "libnvidia-ngx-dlss.so.310.4.0" : "NVNGX_DLSS.DLL"));
        assertTrue(Dlss.hasLibrary(folder));
    }

    @Test
    void aMissingFolderHasNoLibrary(@TempDir Path folder) {
        assertFalse(Dlss.hasLibrary(folder.resolve("absent")));
    }

    @Test
    void beforeVulkanDlssPickedStaysOffAndSaysWhy() {
        Dlss.follow(new UpscaleSettings(Upscaling.DLSS, UpscaleMode.AUTO, Ngx.Preset.AUTO, 0));
        assertFalse(Dlss.running());
        assertEquals("Vulkan is not up yet", Dlss.unavailable());
    }

    /** NVIDIA's chip IDs: Turing and Ampere below 0x2600, Ada and Blackwell from it. */
    @Test
    void rtx40AndNewerRunFp8() {
        assertFalse(gpu("NVIDIA GeForce RTX 2080 Ti", 0x10DE, 0x1E04, true).fp8());
        assertFalse(gpu("NVIDIA GeForce RTX 3060", 0x10DE, 0x2503, true).fp8());
        assertFalse(gpu("NVIDIA RTX A4000", 0x10DE, 0x24B0, true).fp8());
        assertTrue(gpu("NVIDIA GeForce RTX 4060", 0x10DE, 0x2882, true).fp8());
        assertTrue(gpu("NVIDIA GeForce RTX 4090", 0x10DE, 0x2684, true).fp8());
        assertTrue(gpu("NVIDIA GeForce RTX 5080", 0x10DE, 0x2C02, true).fp8());
        assertFalse(gpu("AMD Radeon RX 7900 XTX", 0x1002, 0x744C, false).fp8());
        assertTrue(gpu("NVIDIA GeForce RTX 2080 Ti", 0x10DE, 0x1E04, true).nvidia(), "Reflex runs on it");
        assertFalse(gpu("AMD Radeon RX 7900 XTX", 0x1002, 0x744C, false).nvidia());
    }

    /** Only NVIDIA's drivers are asked, as a Radeon RX 9000 has matrix units of its own. */
    @Test
    void anRtxCardHasTheMatrixExtensions() {
        assertTrue(gpu("NVIDIA GeForce RTX 2060", 0x10DE, 0x1F08, true).rtx());
        assertFalse(gpu("NVIDIA GeForce GTX 1660 Ti", 0x10DE, 0x2182, false).rtx());
        assertFalse(gpu("AMD Radeon RX 9070 XT", 0x1002, 0x7550, true).rtx());
    }

    private static DlssGpu gpu(String name, int vendor, int device, boolean matrices) {
        return DlssGpu.of(name, vendor, device, () -> matrices);
    }

    /** Auto leaves NVIDIA's pick where FP8 runs M and L fast, and asks for K everywhere else. */
    @Test
    void autoModelSuitsTheGpu() {
        DlssGpu older = gpu("NVIDIA GeForce RTX 3080", 0x10DE, 0x2206, true);
        DlssGpu newer = gpu("NVIDIA GeForce RTX 5080", 0x10DE, 0x2C02, true);
        assertEquals(Ngx.Preset.K, Dlss.model(Ngx.Preset.AUTO, older));
        assertEquals(Ngx.Preset.AUTO, Dlss.model(Ngx.Preset.AUTO, newer));
        assertEquals(Ngx.Preset.M, Dlss.model(Ngx.Preset.M, older), "the player's pick stays");
        assertEquals(Ngx.Preset.L, Dlss.model(Ngx.Preset.L, newer));
        assertEquals(Ngx.Preset.AUTO, Dlss.model(Ngx.Preset.AUTO, null), "no GPU known");
    }

    /** NVSDK_NGX_Feature_Support_Result: the card first, then the driver, then the OS. */
    @Test
    void ngxSaysWhyTheGpuCantRunDlss() {
        assertNull(Dlss.unsupportedReason(0));
        assertNull(Dlss.unsupportedReason(1), "no check present");
        assertEquals("DLSS needs an NVIDIA RTX graphics card.", Dlss.unsupportedReason(4 | 2));
        assertEquals("DLSS needs a newer NVIDIA driver.", Dlss.unsupportedReason(2));
        assertEquals("DLSS needs a newer version of Windows.", Dlss.unsupportedReason(8));
    }

    @Test
    void eachModeHasAName() throws IOException {
        try (InputStream stream = DlssTest.class.getResourceAsStream("/assets/chimera/lang/en_us.json")) {
            JsonObject names = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8))
                    .getAsJsonObject();
            for (UpscaleQuality mode : UpscaleQuality.values()) {
                assertTrue(names.has("chimera.dlss.mode." + mode.name().toLowerCase(Locale.ROOT)), mode.name());
            }
        }
    }
}
