// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import com.sun.net.httpserver.HttpServer;
import net.chimera.config.Upscaling;
import net.chimera.framegen.FrameGenerationMethod;
import net.chimera.framegen.FrameGenerationSettings;
import net.chimera.framegen.ReflexMode;
import net.chimera.shaderpack.IrisColorFormats;
import net.chimera.upscale.UpscaleQuality;
import net.chimera.upscale.UpscaleSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_D16_UNORM;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_D24_UNORM_S8_UINT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_D32_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_D32_SFLOAT_S8_UINT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R16G16_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_X8_D24_UNORM_PACK32;

/** FSR's render sizes, the version it runs, and AMD's libraries in chimera/fsr. */
final class FsrTest {
    /** The SHA-256 of "abc". */
    private static final String ABC = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    /** The ratios of AMD's quality modes, cut to whole pixels. */
    @Test
    void eachQualityHasAmdsRatio() {
        assertEquals(2560, Fsr.renderSize(2560, UpscaleQuality.DLAA));
        assertEquals(1706, Fsr.renderSize(2560, UpscaleQuality.QUALITY));
        assertEquals(1505, Fsr.renderSize(2560, UpscaleQuality.BALANCED));
        assertEquals(1280, Fsr.renderSize(2560, UpscaleQuality.PERFORMANCE));
        assertEquals(853, Fsr.renderSize(2560, UpscaleQuality.ULTRA_PERFORMANCE));
    }

    /** The newest FSR 4 runs where it can, a driver's too; a driver's own FSR 3 is one nobody has tried. */
    @Test
    void theNewestVersionThatCanRunDoes() {
        FsrApi.Version drivers = new FsrApi.Version(1, "FSR 4.1.3 *");
        FsrApi.Version four = new FsrApi.Version(2, "4.1.2");
        FsrApi.Version three = new FsrApi.Version(4, "3.1.6");
        List<FsrApi.Version> all = List.of(new FsrApi.Version(0, "5.0.0 *"), drivers, four,
                new FsrApi.Version(3, "3.1.7 *"), three, new FsrApi.Version(5, "2.3.4"));
        assertEquals(drivers, Fsr.choose(all, FsrVersion.AUTO, true));
        assertEquals(drivers, Fsr.choose(all, FsrVersion.FSR4, true));
        assertEquals(three, Fsr.choose(all, FsrVersion.FSR3, true));
        assertEquals(three, Fsr.choose(all, FsrVersion.AUTO, false), "a device without what FSR 4 needs");
        assertEquals(three, Fsr.choose(all, FsrVersion.FSR4, false), "FSR 3.1 stands in");
        assertNull(Fsr.choose(List.of(four, new FsrApi.Version(5, "2.3.4")), FsrVersion.AUTO, false));
    }

    /** The settings page gives one reason: the card, what AMD's library offers it, a restart, or the driver. */
    @Test
    void theReasonForNoFsr4IsNamed() {
        FsrApi.Version three = new FsrApi.Version(4, "3.1.6");
        List<FsrApi.Version> both = List.of(new FsrApi.Version(2, "4.1.2"), three);
        assertTrue(Fsr.fsr4Block(both, Fsr4Device.State.OTHER_CARD, List.of()).contains("Radeon"));
        for (Fsr4Device.State radeon : List.of(Fsr4Device.State.NOT_ASKED, Fsr4Device.State.READY)) {
            assertTrue(Fsr.fsr4Block(List.of(three), radeon, List.of()).contains("this card"), "an older Radeon");
        }
        assertTrue(Fsr.fsr4Block(both, Fsr4Device.State.NOT_ASKED, List.of()).contains("restart"));
        assertTrue(Fsr.fsr4Block(both, Fsr4Device.State.REFUSED, List.of()).contains("refused"));
        assertTrue(Fsr.fsr4Block(both, Fsr4Device.State.READY, List.of("shaderInt8")).contains("driver"));
        assertNull(Fsr.fsr4Block(both, Fsr4Device.State.READY, List.of()));
    }

    @Test
    void whatRunsFsr4IsKnownForBothSettings() {
        for (FsrVersion version : FsrVersion.values()) {
            for (boolean hardware : new boolean[]{true, false}) {
                boolean four = version == FsrVersion.FSR4 || version == FsrVersion.AUTO && hardware;
                String mix = version + " on a card with " + (hardware ? "" : "no ") + "hardware for it";
                for (Upscaling method : Upscaling.values()) {
                    UpscaleSettings saved = new UpscaleSettings(method, null, null, version, 0, null, 0, true, false);
                    assertEquals(method == Upscaling.FSR && four, Fsr4Picks.runs(saved, hardware), method + " " + mix);
                }
                for (FrameGenerationMethod method : FrameGenerationMethod.values()) {
                    FrameGenerationSettings saved = new FrameGenerationSettings(method, 2, version, ReflexMode.OFF);
                    assertEquals(method == FrameGenerationMethod.FSR && four, Fsr4Picks.runs(saved, hardware),
                            method + " " + mix);
                }
            }
        }
    }

    /** The way out for a driver that takes the features and fails later names itself on the page. */
    @Test
    void theKeyInTheFileIsTheReason() {
        assertTrue(Fsr.deviceBlock(Fsr4Device.State.TURNED_OFF, List.of()).contains("fsr4=false"));
    }

    /**
     * Every start asks for the libraries' sizes alone, but where Frame Generation is on a damaged one has to count as
     * missing, or the page would say that AMD's failed and offer no download.
     */
    @Test
    void aDamagedLibraryIsMissingOnceItIsWanted(@TempDir Path folder) throws IOException {
        List<FsrLibraries.Library> libraries = List.of(new FsrLibraries.Library("one.dll", 3, ABC));
        assertFalse(FsrLibraries.ready(folder, libraries, false), "not there");
        Files.writeString(folder.resolve("one.dll"), "abd");
        assertTrue(FsrLibraries.ready(folder, libraries, false));
        assertFalse(FsrLibraries.ready(folder, libraries, true));
        Files.writeString(folder.resolve("one.dll"), "abc");
        assertTrue(FsrLibraries.ready(folder, libraries, true));
    }

    /** An RX 7000 runs FSR 4.1 too, but far slower than FSR 3.1, so there the player has to pick it. */
    @Test
    void autoGoesByTheCardsHardware() {
        assertEquals(FsrVersion.FSR4, FsrVersion.AUTO.on(true));
        assertEquals(FsrVersion.FSR3, FsrVersion.AUTO.on(false));
        for (boolean hardware : new boolean[]{true, false}) {
            assertEquals(FsrVersion.FSR4, FsrVersion.FSR4.on(hardware));
            assertEquals(FsrVersion.FSR3, FsrVersion.FSR3.on(hardware));
        }
    }

    /** The log names AMD's return codes and the inputs its library asks for. */
    @Test
    void amdsAnswersReadByName() {
        assertEquals("FFX_API_RETURN_NO_PROVIDER", FsrApi.result(4));
        assertEquals("FfxApiReturnCodes 99", FsrApi.result(99));
        assertEquals("colour, depth, motion", FsrApi.named(0b111));
        assertEquals("nothing", FsrApi.named(0));
    }

    /** Of every format a pack can give a target, the ones FSR reads as they are; the rest go after final, copied. */
    @Test
    void theFormatsPacksUseAreReadOrKnownNotToBe() {
        Set<String> read = IrisColorFormats.tokens().stream()
                .filter(token -> Fsr.reads(IrisColorFormats.of(token).vkFormat())).collect(Collectors.toSet());
        assertEquals(Set.of("RGBA8", "RGB8", "RGBA2", "RGBA4", "R3_G3_B2", "RGB5_A1", "RGB565", "RGB10_A2", "RGBA16F",
                "RGB16F", "RGB9_E5", "RGBA32F", "RGB32F", "R11F_G11F_B10F", "RG16F", "R32F"), read);
        for (String token : List.of("RGBA16", "RGB16", "RGBA16_SNORM", "RGBA8_SNORM", "RGBA8UI")) {
            assertFalse(Fsr.reads(IrisColorFormats.of(token).vkFormat()), token);
        }
    }

    /** The depth VulkanMod may pick, and the motion. */
    @Test
    void everyDepthAndTheMotionAreRead() {
        for (int depth : new int[] {VK_FORMAT_D32_SFLOAT_S8_UINT, VK_FORMAT_D24_UNORM_S8_UINT,
                VK_FORMAT_X8_D24_UNORM_PACK32, VK_FORMAT_D32_SFLOAT, VK_FORMAT_D16_UNORM}) {
            assertTrue(Fsr.reads(depth), "depth format " + depth);
        }
        assertTrue(Fsr.reads(VK_FORMAT_R16G16_SFLOAT), "motion");
    }

    /** A damaged file counts as missing, so the page offers the download again. */
    @Test
    void onlyUnalteredLibrariesAreFound(@TempDir Path folder) throws IOException {
        List<FsrLibraries.Library> libraries = List.of(new FsrLibraries.Library("one.dll", 3, ABC),
                new FsrLibraries.Library("two.dll", 3, ABC));
        Files.writeString(folder.resolve("one.dll"), "abc");
        assertFalse(FsrLibraries.present(folder, libraries), "one missing");
        Files.writeString(folder.resolve("two.dll"), "abd");
        assertFalse(FsrLibraries.present(folder, libraries), "one altered at the same size");
        Files.writeString(folder.resolve("two.dll"), "abc");
        assertTrue(FsrLibraries.present(folder, libraries));
    }

    /** Both files come from one folder, one after the other, and the second's bytes count on from the first's. */
    @Test
    void theDownloadFetchesBothOrFails(@TempDir Path folder) throws Exception {
        byte[] body = "abc".getBytes(StandardCharsets.US_ASCII);
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/signedbin/", exchange -> {
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        try {
            String source = "http://127.0.0.1:" + server.getAddress().getPort() + "/signedbin/";
            AtomicLong progress = new AtomicLong();
            FsrLibraries.fetch(source, List.of(new FsrLibraries.Library("one.dll", 3, ABC),
                    new FsrLibraries.Library("two.dll", 3, ABC)), folder, progress::set);
            assertArrayEquals(body, Files.readAllBytes(folder.resolve("one.dll")));
            assertArrayEquals(body, Files.readAllBytes(folder.resolve("two.dll")));
            assertEquals(6, progress.get());
            // one already there may be in use, so it isn't fetched or written again
            FsrLibraries.fetch("http://127.0.0.1:1/", List.of(new FsrLibraries.Library("one.dll", 3, ABC)), folder,
                    progress::set);
            assertEquals(3, progress.get());
            assertThrows(IOException.class, () -> FsrLibraries.fetch(source, List.of(
                    new FsrLibraries.Library("three.dll", 3, ABC.replace('b', 'c'))), folder, size -> { }));
            assertFalse(Files.exists(folder.resolve("three.dll")), "another file's bytes are dropped");
        } finally {
            server.stop(0);
        }
    }

    /** AMD's loader takes any library of an effect's name the process has, so another copy's is refused. */
    @Test
    void anotherCopyInTheProcessIsRefused(@TempDir(cleanup = CleanupMode.NEVER) Path folder) throws IOException {
        Path sdk = FsrTestDevice.sdk().resolve("signedbin");
        // the process holds the copy past the test's end, so the smallest
        List<FsrLibraries.Library> loader = List.of(FsrLibraries.ALL.getFirst());
        Files.copy(sdk.resolve(FsrLibraries.LOADER), folder.resolve(FsrLibraries.LOADER));
        FsrApi.load(folder, loader, null);
        FsrApi.load(folder, loader, null);
        IOException refused = assertThrows(IOException.class, () -> FsrApi.load(sdk, loader, null));
        assertTrue(refused.getMessage().contains("already runs another"), refused.getMessage());
    }

    /** A library Windows can't load is named without its path, which holds the player's name. */
    @Test
    void aBrokenLibraryIsNamedWithoutItsPath(@TempDir Path folder) throws IOException {
        for (FsrLibraries.Library library : FsrLibraries.ALL) Files.writeString(folder.resolve(library.name()), "no");
        IOException broken = assertThrows(IOException.class, () -> FsrApi.load(folder, FsrLibraries.ALL, null));
        assertTrue(broken.getMessage().contains("amd_fidelityfx_upscaler_vk.dll"), broken.getMessage());
        assertFalse(broken.getMessage().contains(folder.toString()), broken.getMessage());
        assertNull(broken.getCause());
    }

    /** AMD's files from {@code -Pchimera.fsr.dir} are the pinned ones. */
    @Test
    void thePinnedLibrariesAreAmds(@TempDir Path folder) throws IOException {
        Path signed = FsrTestDevice.sdk().resolve("signedbin");
        for (FsrLibraries.Library library : FsrLibraries.ALL) {
            Files.copy(signed.resolve(library.name()), folder.resolve(library.name()),
                    StandardCopyOption.REPLACE_EXISTING);
        }
        assertTrue(FsrLibraries.present(folder, FsrLibraries.ALL));
    }
}
