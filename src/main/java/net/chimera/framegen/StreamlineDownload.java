// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import net.chimera.config.ChimeraConfig;
import net.chimera.dlss.Dlss;
import net.chimera.dlss.LibraryDownload;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Executor;
import java.util.function.LongConsumer;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/**
 * NVIDIA's Frame Generation libraries from the Streamline SDK's release on NVIDIA's GitHub, on the player's click.
 * Each is read out of the zip by its byte range, a hundredth of the whole, and kept only at its pinned size and hash.
 */
public final class StreamlineDownload {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    static final URI ARCHIVE = URI.create("https://github.com/NVIDIA-RTX/Streamline/releases/download/v"
            + StreamlineLibraries.VERSION + "/streamline-sdk-v" + StreamlineLibraries.VERSION + ".zip");
    private static final long TOTAL = StreamlineLibraries.ALL.stream().mapToLong(StreamlineLibraries.Library::size)
            .sum();
    private static final int PARTIAL_CONTENT = 206;
    public static final LibraryDownload DOWNLOAD = new LibraryDownload("Streamline", TOTAL, received -> {
        Path folder = Files.createDirectories(Dlss.folder());
        long before = 0;
        for (StreamlineLibraries.Library library : StreamlineLibraries.ALL) {
            long start = before;
            fetch(ARCHIVE, library, folder, arrived -> received.accept(start + arrived));
            before += library.size();
        }
        LOGGER.info("[chimera] Streamline {} libraries downloaded", StreamlineLibraries.VERSION);
    });

    private StreamlineDownload() {}

    /** Whether the player can download the libraries now. */
    public static boolean offered() {
        return FrameGeneration.needsLibraries();
    }

    /** Downloads them; then the next starts have Streamline ready, and {@code done} runs on main. */
    public static void start(Executor main, Runnable done) {
        DOWNLOAD.start(main, () -> {
            ChimeraConfig.get().setStreamlineUse(StreamlineUse.NOW);
            done.run();
        });
    }

    /** Inflates {@code library}'s byte range of {@code archive} into {@code folder}; a whole archive is refused. */
    static void fetch(URI archive, StreamlineLibraries.Library library, Path folder, LongConsumer progress)
            throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(archive)
                .header("Range", "bytes=" + library.offset() + "-" + (library.offset() + library.packed() - 1));
        LibraryDownload.fetch(request, PARTIAL_CONTENT, progress, (body, received) -> {
            Inflater inflater = new Inflater(true);
            try (InputStream inflated = new InflaterInputStream(body, inflater)) {
                LibraryDownload.save(inflated, folder.resolve(library.name()),
                        folder.resolve(library.name() + ".download"), library.size(), library.sha256(), received);
            } finally {
                inflater.end();
            }
        });
    }
}
