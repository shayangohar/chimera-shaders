// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import net.chimera.dlss.LibraryDownload;
import net.chimera.upscale.Upscaler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.LongConsumer;

/**
 * AMD's two FSR libraries for Vulkan, from AMD's GitHub on the player's click, and used only at their pinned sizes
 * and hashes: Chimera's structs are this version's.
 */
public final class FsrLibraries {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    static final String VERSION = "2.4.0";
    private static final String KIT = "/v" + VERSION + "/Kits/FidelityFX/";
    static final String SOURCE = "https://raw.githubusercontent.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK" + KIT
            + "signedbin/";
    /** The MIT licence, which names both libraries. */
    public static final URI LICENCE = URI.create(
            "https://github.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK/blob" + KIT + "docs/license.md");
    static final String LOADER = "amd_fidelityfx_loader_vk.dll";

    record Library(String name, long size, String sha256) {}

    /** The loader finds the upscaler in its own folder. */
    static final List<Library> ALL = List.of(
            new Library(LOADER, 39_184, "38a56a01fb3565c0757d9f5c1e4e69de4b65e5f2e5769b323b200dc1f142bab9"),
            new Library("amd_fidelityfx_upscaler_vk.dll", 36_135_696,
                    "4a7e895af6e0b615d40a84d59eb8c2b1054ad91cdd0c739567940270d51bdab7"));

    public static final LibraryDownload DOWNLOAD = new LibraryDownload("FSR libraries",
            ALL.stream().mapToLong(Library::size).sum(), received -> {
        fetch(SOURCE, ALL, Files.createDirectories(Fsr.folder()), received);
        LOGGER.info("[chimera] FSR SDK {} libraries downloaded", VERSION);
    });

    private FsrLibraries() {}

    /** Downloads both; then FSR takes them and {@code done} runs on main. */
    public static void start(Executor main, Runnable done) {
        DOWNLOAD.start(main, () -> {
            Upscaler.findLibraries();
            done.run();
        });
    }

    /** Fetches {@code libraries} from {@code source} into {@code folder}, each kept only at its size and hash. */
    static void fetch(String source, List<Library> libraries, Path folder, LongConsumer progress)
            throws IOException, InterruptedException {
        long before = 0;
        for (Library library : libraries) {
            long start = before;
            LibraryDownload.fetch(HttpRequest.newBuilder(URI.create(source + library.name())), 200,
                    arrived -> progress.accept(start + arrived), (body, received) -> LibraryDownload.save(body,
                            folder.resolve(library.name()), folder.resolve(library.name() + ".download"),
                            library.size(), library.sha256(), received));
            before += library.size();
        }
    }

    /** Whether {@code folder} holds both at their sizes; {@link #verify} reads them whole. */
    static boolean present(Path folder) {
        for (Library library : ALL) {
            try {
                if (Files.size(folder.resolve(library.name())) != library.size()) return false;
            } catch (IOException missing) {
                return false;
            }
        }
        return true;
    }

    /** Throws unless both files in {@code folder} are AMD's. */
    static void verify(Path folder) throws IOException {
        for (Library library : ALL) {
            if (!library.sha256().equals(LibraryDownload.sha256(folder.resolve(library.name())))) {
                throw new IOException(library.name() + " is not AMD's " + VERSION + " file");
            }
        }
    }
}
