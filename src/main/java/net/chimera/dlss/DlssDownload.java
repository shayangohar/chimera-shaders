// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import org.lwjgl.system.Platform;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;

/** NVIDIA's DLSS library from NVIDIA's GitHub, on the player's click, kept only at the pinned size and SHA-256. */
public final class DlssDownload {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    static final String VERSION = "310.9.16";
    static final URI LIBRARY = URI.create("https://raw.githubusercontent.com/NVIDIA/DLSS/v" + VERSION
            + "/lib/Windows_x86_64/rel/nvngx_dlss.dll");
    public static final URI LICENCE = URI.create("https://github.com/NVIDIA/DLSS/blob/v" + VERSION + "/LICENSE.txt");
    /** How long a download may go without a byte. */
    public static final Duration STALL = Duration.ofSeconds(30);
    static final long SIZE = 58_956_912L;
    static final String SHA_256 = "d00b5b0ab29c3ca101b70c3a5ecb3a01b7ef33766a3383a28a18623083e6123e";
    static final String FILE = "nvngx_dlss.dll";
    /** The download in progress; named so it never counts as the library. */
    static final String PART = "nvngx_dlss.download";

    public enum State { READY, RUNNING, DONE, FAILED }

    private static final AtomicLong RECEIVED = new AtomicLong();
    private static volatile State state = State.READY;
    private static volatile String failure;

    private DlssDownload() {}

    /** Whether the player can download the library now. */
    public static boolean offered() {
        return Platform.get() == Platform.WINDOWS && Dlss.needsLibrary();
    }

    public static State state() {
        return state;
    }

    /** How much has arrived, from 0 to 100. */
    public static int percent() {
        return (int) (RECEIVED.get() * 100 / SIZE);
    }

    /** Why the last download failed, or null. */
    public static String failure() {
        return failure;
    }

    /** Downloads the library unless a download runs or finished; then DLSS takes it and {@code done} runs on main. */
    public static synchronized void start(Executor main, Runnable done) {
        if (state == State.RUNNING || state == State.DONE) return;
        state = State.RUNNING;
        failure = null;
        RECEIVED.set(0);
        Thread download = new Thread(() -> run(main, done), "Chimera DLSS download");
        download.setDaemon(true);
        download.start();
    }

    private static void run(Executor main, Runnable done) {
        try {
            fetch(LIBRARY, Dlss.folder().resolve(FILE), SIZE, SHA_256, RECEIVED::set);
            LOGGER.info("[chimera] DLSS library {} downloaded", VERSION);
            main.execute(() -> {
                state = State.DONE;
                Dlss.findLibrary();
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
        state = State.FAILED;
        // HttpClient's ConnectException keeps its reason in the cause
        Throwable cause = failed.getCause();
        LOGGER.warn("[chimera] DLSS library download failed: {}{}", failed, cause == null ? "" : " (" + cause + ")");
    }

    /** Fetches {@code from} into {@code target}, following redirects; see {@link #save}. */
    static void fetch(URI from, Path target, long size, String sha256, LongConsumer progress)
            throws IOException, InterruptedException {
        try (HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(20)).build()) {
            HttpRequest request = HttpRequest.newBuilder(from).timeout(Duration.ofSeconds(30)).build();
            HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (StallWatch watch = new StallWatch(STALL)) {
                try (InputStream body = response.body()) {
                    if (response.statusCode() != 200) throw new IOException("HTTP " + response.statusCode());
                    save(body, target, size, sha256, received -> {
                        watch.progress();
                        progress.accept(received);
                    });
                } catch (IOException cut) {
                    throw watch.stalled() ? new IOException("the download stalled") : cut;
                }
            }
        }
    }

    /** Writes {@code body} through {@link #PART}, moved to {@code target} only at {@code size} bytes and hash. */
    static void save(InputStream body, Path target, long size, String sha256, LongConsumer progress)
            throws IOException {
        save(body, target, target.resolveSibling(PART), size, sha256, progress);
    }

    /** Writes {@code body} through {@code part}, moved to {@code target} only at {@code size} bytes and hash. */
    public static void save(InputStream body, Path target, Path part, long size, String sha256,
            LongConsumer progress) throws IOException {
        MessageDigest digest = sha256();
        long total = 0;
        try {
            try (OutputStream out = Files.newOutputStream(part)) {
                byte[] buffer = new byte[1 << 16];
                for (int read = body.read(buffer); read >= 0; read = body.read(buffer)) {
                    total += read;
                    if (total > size) throw new IOException("more than " + size + " bytes");
                    digest.update(buffer, 0, read);
                    out.write(buffer, 0, read);
                    progress.accept(total);
                }
            }
            if (total != size) throw new IOException("only " + total + " of " + size + " bytes");
            String got = HexFormat.of().formatHex(digest.digest());
            if (!got.equals(sha256)) throw new IOException("not NVIDIA's file");
            Files.move(part, target, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            try {
                Files.deleteIfExists(part);
            } catch (IOException held) {
                // a part file held open is overwritten next time; the download's own failure matters more
            }
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException(missing);
        }
    }
}
