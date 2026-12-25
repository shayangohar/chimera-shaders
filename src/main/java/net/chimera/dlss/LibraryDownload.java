// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;

/** A download of a vendor's libraries on the player's click: its state for the settings page, and what each shares. */
public final class LibraryDownload {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    /** How long a download may go without a byte. */
    private static final Duration STALL = Duration.ofSeconds(30);

    public enum State { READY, RUNNING, DONE, FAILED }

    /** Fetches the files, telling how many bytes have arrived. */
    public interface Job {
        void run(LongConsumer received) throws IOException, InterruptedException;
    }

    /** Reads a response's body, telling how many bytes have arrived. */
    public interface Reader {
        void read(InputStream body, LongConsumer received) throws IOException;
    }

    private final String name;
    private final long total;
    private final Job job;
    private final AtomicLong received = new AtomicLong();
    private volatile State state = State.READY;
    private volatile String failure;

    /** The log and the thread call it {@code name}; {@code job} reports up to {@code total} bytes. */
    public LibraryDownload(String name, long total, Job job) {
        this.name = name;
        this.total = total;
        this.job = job;
    }

    public State state() {
        return state;
    }

    /** How much has arrived, from 0 to 100. */
    public int percent() {
        return (int) (received.get() * 100 / total);
    }

    /** Why the last download failed, or null. */
    public String failure() {
        return failure;
    }

    /** Runs the job unless it runs already; then {@code done} runs on main. */
    public synchronized void start(Executor main, Runnable done) {
        if (state == State.RUNNING) return;
        state = State.RUNNING;
        failure = null;
        received.set(0);
        Thread download = new Thread(() -> run(main, done), "Chimera " + name + " download");
        download.setDaemon(true);
        download.start();
    }

    private void run(Executor main, Runnable done) {
        try {
            job.run(received::set);
            main.execute(() -> {
                state = State.DONE;
                done.run();
            });
        } catch (IOException | RuntimeException failed) {
            fail(failed);
        } catch (InterruptedException interrupted) {
            fail(interrupted);
            Thread.currentThread().interrupt();
        }
    }

    private void fail(Exception failed) {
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
        LOGGER.warn("[chimera] {} download failed: {}{}", name, failed, cause == null ? "" : " (" + cause + ")");
    }

    /** Sends {@code request}, following redirects, and hands {@code reader} the body of a {@code status} answer. */
    public static void fetch(HttpRequest.Builder request, int status, LongConsumer progress, Reader reader)
            throws IOException, InterruptedException {
        try (HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(20)).build()) {
            HttpResponse<InputStream> response = client.send(request.timeout(Duration.ofSeconds(30)).build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            try (StallWatch watch = new StallWatch(STALL)) {
                try (InputStream body = response.body()) {
                    if (response.statusCode() != status) throw new IOException("HTTP " + response.statusCode());
                    reader.read(body, received -> {
                        watch.progress();
                        progress.accept(received);
                    });
                } catch (IOException cut) {
                    throw watch.stalled() ? new IOException("the download stalled") : cut;
                }
            }
        }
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
            if (!got.equals(sha256)) throw new IOException("the file is not the expected one");
            Files.move(part, target, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            try {
                Files.deleteIfExists(part);
            } catch (IOException held) {
                // a part file held open is overwritten next time; the download's own failure matters more
            }
        }
    }

    /** The file's SHA-256 in hex, or null when it can't be read. */
    public static String sha256(Path file) {
        try (DigestInputStream in = new DigestInputStream(Files.newInputStream(file), sha256())) {
            in.transferTo(OutputStream.nullOutputStream());
            return HexFormat.of().formatHex(in.getMessageDigest().digest());
        } catch (IOException unreadable) {
            return null;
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
