// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DlssDownloadTest {
    private static final byte[] BODY = "abc".getBytes(StandardCharsets.US_ASCII);
    private static final String BODY_SHA_256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    @Test
    void theLibraryLandsOnlyAtNvidiasSizeAndHash(@TempDir Path folder) throws IOException {
        Path target = folder.resolve(DlssDownload.FILE);
        AtomicLong progress = new AtomicLong();
        DlssDownload.save(new ByteArrayInputStream(BODY), target, BODY.length, BODY_SHA_256, progress::set);
        assertArrayEquals(BODY, Files.readAllBytes(target));
        assertEquals(BODY.length, progress.get());
        assertFalse(Files.exists(folder.resolve(DlssDownload.PART)));
    }

    @Test
    void anyOtherFileIsDropped(@TempDir Path folder) {
        Path target = folder.resolve(DlssDownload.FILE);
        String wrongHash = BODY_SHA_256.replace('b', 'c');
        assertThrows(IOException.class, () -> DlssDownload.save(new ByteArrayInputStream(BODY), target,
                BODY.length, wrongHash, size -> { }), "another hash");
        assertThrows(IOException.class, () -> DlssDownload.save(new ByteArrayInputStream(BODY), target,
                BODY.length + 1, BODY_SHA_256, size -> { }), "cut short");
        assertThrows(IOException.class, () -> DlssDownload.save(new ByteArrayInputStream(BODY), target,
                BODY.length - 1, BODY_SHA_256, size -> { }), "too long");
        assertFalse(Files.exists(target));
        assertFalse(Files.exists(folder.resolve(DlssDownload.PART)));
    }

    /** A download cut off midway leaves its partial file, which NGX's folder check must not take for the library. */
    @Test
    void aPartialDownloadIsNoLibrary(@TempDir Path folder) throws IOException {
        Files.write(folder.resolve(DlssDownload.PART), BODY);
        assertFalse(Dlss.hasLibrary(folder));
    }

    /** GitHub's raw URLs may redirect; anything but 200 at the end fails. */
    @Test
    void theFetchFollowsRedirectsAndRefusesErrors(@TempDir Path folder) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/moved", exchange -> {
            exchange.getResponseHeaders().add("Location", "/library");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/library", exchange -> {
            exchange.sendResponseHeaders(200, BODY.length);
            try (OutputStream body = exchange.getResponseBody()) {
                body.write(BODY);
            }
        });
        server.createContext("/missing", exchange -> {
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            Path target = folder.resolve(DlssDownload.FILE);
            IOException missing = assertThrows(IOException.class, () -> DlssDownload.fetch(URI.create(base
                    + "/missing"), target, BODY.length, BODY_SHA_256, size -> { }));
            assertEquals("HTTP 404", missing.getMessage());
            DlssDownload.fetch(URI.create(base + "/moved"), target, BODY.length, BODY_SHA_256, size -> { });
            assertTrue(Files.exists(target));
        } finally {
            server.stop(0);
        }
    }
}
