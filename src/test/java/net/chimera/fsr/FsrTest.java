// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import com.sun.net.httpserver.HttpServer;
import net.chimera.shaderpack.IrisColorFormats;
import net.chimera.upscale.UpscaleQuality;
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

    /** FSR 4 needs a device Chimera doesn't make, and a driver's own FSR 3 is one nobody has tried. */
    @Test
    void theLibrarysNewestFsr3Runs() {
        FsrApi.Version own = new FsrApi.Version(3, "3.1.6");
        assertEquals(own, Fsr.choose(List.of(new FsrApi.Version(1, "4.1.2"), new FsrApi.Version(2, "3.1.7 *"), own,
                new FsrApi.Version(4, "2.3.4"))));
        assertNull(Fsr.choose(List.of(new FsrApi.Version(1, "4.1.2"), new FsrApi.Version(4, "2.3.4"))));
    }

    /** Of every format a pack can give a target, the ones FSR reads as they are; the rest go after final, copied. */
    @Test
    void theFormatsPacksUseAreReadOrKnownNotToBe() {
        Set<String> read = IrisColorFormats.tokens().stream()
                .filter(token -> Fsr.reads(IrisColorFormats.of(token).vkFormat())).collect(Collectors.toSet());
        assertEquals(Set.of("RGBA8", "RGB8", "RGBA2", "RGBA4", "R3_G3_B2", "RGB5_A1", "RGB565", "RGB10_A2", "RGBA16F",
                "RGB16F", "RGB9_E5", "RGBA32F", "RGB32F", "R11F_G11F_B10F", "RG16F"), read);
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
