// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import net.chimera.upscale.Upscaler;
import org.lwjgl.system.Platform;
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

/** NVIDIA's DLSS library from NVIDIA's GitHub, on the player's click, kept only at the pinned size and SHA-256. */
public final class DlssDownload {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    static final String VERSION = "310.9.16";
    static final URI LIBRARY = URI.create("https://raw.githubusercontent.com/NVIDIA/DLSS/v" + VERSION
            + "/lib/Windows_x86_64/rel/nvngx_dlss.dll");
    /** The RTX SDKs licence, which also covers Frame Generation's library. */
    public static final URI LICENCE = URI.create("https://github.com/NVIDIA/DLSS/blob/v" + VERSION + "/LICENSE.txt");
    static final long SIZE = 58_956_912L;
    static final String SHA_256 = "d00b5b0ab29c3ca101b70c3a5ecb3a01b7ef33766a3383a28a18623083e6123e";
    static final String FILE = "nvngx_dlss.dll";
    /** The download in progress; named so it never counts as the library. */
    static final String PART = "nvngx_dlss.download";
    public static final LibraryDownload DOWNLOAD = new LibraryDownload("DLSS library", SIZE, received -> {
        fetch(LIBRARY, Files.createDirectories(Dlss.folder()).resolve(FILE), SIZE, SHA_256, received);
        LOGGER.info("[chimera] DLSS library {} downloaded", VERSION);
    });

    private DlssDownload() {}

    /** Whether the player can download the library now. */
    public static boolean offered() {
        return Platform.get() == Platform.WINDOWS && Dlss.needsLibrary();
    }

    /** Downloads the library unless a download runs or finished; then DLSS takes it and {@code done} runs on main. */
    public static void start(Executor main, Runnable done) {
        if (DOWNLOAD.state() == LibraryDownload.State.DONE) return;
        DOWNLOAD.start(main, () -> {
            Upscaler.findLibraries();
            done.run();
        });
    }

    /** Fetches {@code from} into {@code target}; see {@link #save}. */
    static void fetch(URI from, Path target, long size, String sha256, LongConsumer progress)
            throws IOException, InterruptedException {
        LibraryDownload.fetch(HttpRequest.newBuilder(from), 200, progress,
                (body, received) -> save(body, target, size, sha256, received));
    }

    /** Writes {@code body} through {@link #PART}, moved to {@code target} only at {@code size} bytes and hash. */
    static void save(InputStream body, Path target, long size, String sha256, LongConsumer progress)
            throws IOException {
        LibraryDownload.save(body, target, target.resolveSibling(PART), size, sha256, progress);
    }
}
