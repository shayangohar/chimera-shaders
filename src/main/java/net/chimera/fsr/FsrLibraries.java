// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import net.chimera.dlss.LibraryDownload;
import net.chimera.framegen.FrameGeneration;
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
 * AMD's FSR libraries for Vulkan, from AMD's GitHub on the player's click, and used only at their pinned sizes and
 * hashes: Chimera's structs are this version's. Upscaling and Frame Generation have one each, behind one loader.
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

    private static final Library LOADS = new Library(LOADER, 39_184,
            "38a56a01fb3565c0757d9f5c1e4e69de4b65e5f2e5769b323b200dc1f142bab9");
    /** The loader finds the others in its own folder. */
    static final List<Library> ALL = List.of(LOADS, new Library("amd_fidelityfx_upscaler_vk.dll", 36_135_696,
            "4a7e895af6e0b615d40a84d59eb8c2b1054ad91cdd0c739567940270d51bdab7"));
    static final List<Library> FRAMES = List.of(LOADS, new Library("amd_fidelityfx_framegeneration_vk.dll", 36_806_928,
            "d002dabff8c5e71eaa715fc99438cd4dc81230262a7897b16bc402efec3498b4"));

    public static final LibraryDownload DOWNLOAD = download("FSR libraries", ALL);
    public static final LibraryDownload FRAMES_DOWNLOAD = download("FSR Frame Generation libraries", FRAMES);

    /** Whether Frame Generation's were in place, whole and unaltered, at the last look. */
    private static boolean framesFound;

    private FsrLibraries() {}

    private static LibraryDownload download(String name, List<Library> libraries) {
        return new LibraryDownload(name, libraries.stream().mapToLong(Library::size).sum(), received -> {
            fetch(SOURCE, libraries, Files.createDirectories(Fsr.folder()), received);
            LOGGER.info("[chimera] FSR SDK {}: {} downloaded", VERSION, name);
        });
    }

    /** Takes Frame Generation's libraries once they're in chimera/fsr, downloaded or copied. */
    public static boolean findFrames() {
        if (!framesFound) framesFound = present(Fsr.folder(), FRAMES);
        return framesFound;
    }

    /**
     * Whether to make the device ready for Frame Generation's. Every start asks, so their sizes do until it is
     * {@code wanted}: a damaged one then has to count as missing, for the page to offer the download.
     */
    public static boolean framesReady(boolean wanted) {
        return framesFound || ready(Fsr.folder(), FRAMES, wanted);
    }

    static boolean ready(Path folder, List<Library> libraries, boolean wanted) {
        return wanted ? present(folder, libraries) : sized(folder, libraries);
    }

    /** Downloads Frame Generation's; then what only waited for them runs, and {@code done} runs on main. */
    public static void startFrames(Executor main, Runnable done) {
        FRAMES_DOWNLOAD.start(main, () -> {
            FrameGeneration.framesArrived();
            done.run();
        });
    }

    /** Downloads both; then FSR takes them and {@code done} runs on main. */
    public static void start(Executor main, Runnable done) {
        DOWNLOAD.start(main, () -> {
            Upscaler.findLibraries();
            done.run();
        });
    }

    /**
     * Fetches {@code libraries} from {@code source} into {@code folder}, each kept only at its size and hash. One
     * that's there already stays: the process may hold it open, as upscaling does the loader.
     */
    static void fetch(String source, List<Library> libraries, Path folder, LongConsumer progress)
            throws IOException, InterruptedException {
        long before = 0;
        for (Library library : libraries) {
            long start = before;
            before += library.size();
            if (present(folder, List.of(library))) {
                progress.accept(before);
                continue;
            }
            LibraryDownload.fetch(HttpRequest.newBuilder(URI.create(source + library.name())), 200,
                    arrived -> progress.accept(start + arrived), (body, received) -> LibraryDownload.save(body,
                            folder.resolve(library.name()), folder.resolve(library.name() + ".download"),
                            library.size(), library.sha256(), received));
        }
    }

    /** Whether {@code folder} holds every one of {@code libraries}, byte for byte. */
    static boolean present(Path folder, List<Library> libraries) {
        // sizes first, as the settings page asks at every rebuild
        return sized(folder, libraries) && libraries.stream().allMatch(library ->
                library.sha256().equals(LibraryDownload.sha256(folder.resolve(library.name()))));
    }

    private static boolean sized(Path folder, List<Library> libraries) {
        return libraries.stream().allMatch(library -> folder.resolve(library.name()).toFile().length()
                == library.size());
    }
}
