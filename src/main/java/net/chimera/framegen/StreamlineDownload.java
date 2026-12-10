// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import net.chimera.dlss.Dlss;
import net.chimera.dlss.DlssDownload;
import net.chimera.dlss.StallWatch;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/**
 * NVIDIA's Frame Generation libraries from the Streamline SDK's release on NVIDIA's GitHub, on the player's click.
 * Each is read out of the release's zip by its own byte range, a hundredth of the whole, and kept only at the
 * pinned size and SHA-256.
 */
public final class StreamlineDownload {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    static final URI ARCHIVE = URI.create("https://github.com/NVIDIA-RTX/Streamline/releases/download/v"
            + StreamlineLibraries.VERSION + "/streamline-sdk-v" + StreamlineLibraries.VERSION + ".zip");
    /** The RTX SDKs licence, which covers Frame Generation's own library; Streamline itself is MIT. */
    public static final URI LICENCE = DlssDownload.LICENCE;
    private static final long TOTAL = StreamlineLibraries.ALL.stream().mapToLong(StreamlineLibraries.Library::size)
            .sum();
    /** HTTP's answer to a range it serves. */
    private static final int PARTIAL_CONTENT = 206;

    private static final AtomicLong RECEIVED = new AtomicLong();
    private static volatile DlssDownload.State state = DlssDownload.State.READY;
    private static volatile String failure;

    private StreamlineDownload() {}

    /** Whether the player can download the libraries now. */
    public static boolean offered() {
        return FrameGeneration.needsLibraries();
    }

    public static DlssDownload.State state() {
        return state;
    }

    /** How much has arrived, from 0 to 100. */
    public static int percent() {
        return (int) (RECEIVED.get() * 100 / TOTAL);
    }

    /** Why the last download failed, or null. */
    public static String failure() {
        return failure;
    }

    /** Downloads the libraries unless a download runs; then {@code done} runs on main. */
    public static synchronized void start(Executor main, Runnable done) {
        if (state == DlssDownload.State.RUNNING) return;
        state = DlssDownload.State.RUNNING;
        failure = null;
        RECEIVED.set(0);
        Thread download = new Thread(() -> run(main, done), "Chimera Streamline download");
        download.setDaemon(true);
        download.start();
    }

    private static void run(Executor main, Runnable done) {
        try {
            Path folder = Files.createDirectories(Dlss.folder());
            long before = 0;
            for (StreamlineLibraries.Library library : StreamlineLibraries.ALL) {
                long start = before;
                fetch(ARCHIVE, library, folder, received -> RECEIVED.set(start + received));
                before += library.size();
            }
            LOGGER.info("[chimera] Streamline {} libraries downloaded", StreamlineLibraries.VERSION);
            main.execute(() -> {
                state = DlssDownload.State.DONE;
                done.run();
            });
        } catch (IOException | RuntimeException failed) {
            fail(failed);
        } catch (InterruptedException interrupted) {
            fail(interrupted);
            Thread.currentThread().interrupt();
        }
    }

    private static void fail(Exception failed) {
        if (failed instanceof ConnectException) {
            failure = "can't reach GitHub";
        } else if (failed instanceof FileSystemException) {
            failure = "can't write to the folder";
        } else {
            failure = failed.getMessage() == null ? failed.getClass().getSimpleName() : failed.getMessage();
        }
        state = DlssDownload.State.FAILED;
        // HttpClient's ConnectException keeps its reason in the cause
        Throwable cause = failed.getCause();
        LOGGER.warn("[chimera] Streamline download failed: {}{}", failed, cause == null ? "" : " (" + cause + ")");
    }

    /**
     * Fetches {@code library}'s bytes of {@code archive}, following redirects, and inflates them into
     * {@code folder}; the file lands only at its size and hash. A server that answers with the whole archive is
     * refused.
     */
    static void fetch(URI archive, StreamlineLibraries.Library library, Path folder, LongConsumer progress)
            throws IOException, InterruptedException {
        try (HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(20)).build()) {
            HttpRequest request = HttpRequest.newBuilder(archive).timeout(Duration.ofSeconds(30))
                    .header("Range", "bytes=" + library.offset() + "-" + (library.offset() + library.packed() - 1))
                    .build();
            HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream body = response.body(); StallWatch watch = new StallWatch(DlssDownload.STALL)) {
                if (response.statusCode() != PARTIAL_CONTENT) throw new IOException("HTTP " + response.statusCode());
                Inflater inflater = new Inflater(true);
                try (InputStream inflated = new InflaterInputStream(body, inflater)) {
                    Path target = folder.resolve(library.name());
                    DlssDownload.save(inflated, target, folder.resolve(library.name() + ".download"), library.size(),
                            library.sha256(), received -> {
                                watch.progress();
                                progress.accept(received);
                            });
                } catch (IOException cut) {
                    throw watch.stalled() ? new IOException("the download stalled") : cut;
                } finally {
                    inflater.end();
                }
            }
        }
    }
}
