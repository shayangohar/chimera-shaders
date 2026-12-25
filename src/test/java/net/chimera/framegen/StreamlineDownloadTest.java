// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A library read out of a release zip by its byte range, from a server on this machine. */
class StreamlineDownloadTest {
    private static final String NAME = "sl.test.dll";

    /** A zip as NVIDIA's release is one, the wanted file deflated between others. */
    private record Archive(byte[] bytes, StreamlineLibraries.Library library, byte[] content) {
        static Archive make() throws IOException {
            byte[] content = new byte[70_000];
            for (int index = 0; index < content.length; index++) content[index] = (byte) (index * 31 / 7);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
                zip.putNextEntry(new ZipEntry("docs/first.txt"));
                zip.write("before".repeat(500).getBytes(StandardCharsets.UTF_8));
                zip.putNextEntry(new ZipEntry("bin/x64/" + NAME));
                zip.write(content);
                zip.putNextEntry(new ZipEntry("docs/last.txt"));
                zip.write("after".repeat(500).getBytes(StandardCharsets.UTF_8));
            }
            byte[] archive = bytes.toByteArray();
            // the entry's local header: its data follows the name and the extra field
            int header = indexOf(archive, ("bin/x64/" + NAME).getBytes(StandardCharsets.UTF_8)) - 30;
            ByteBuffer local = ByteBuffer.wrap(archive).order(ByteOrder.LITTLE_ENDIAN);
            int offset = header + 30 + local.getShort(header + 26) + local.getShort(header + 28);
            int next = indexOf(archive, "docs/last.txt".getBytes(StandardCharsets.UTF_8)) - 30;
            // Java's zip writes a sixteen-byte descriptor after a streamed entry's data
            int packed = next - 16 - offset;
            return new Archive(archive, new StreamlineLibraries.Library(NAME, content.length, sha256(content), true,
                    offset, packed), content);
        }

        Archive expecting(String sha256) {
            return new Archive(bytes, new StreamlineLibraries.Library(NAME, library.size(), sha256, true,
                    library.offset(), library.packed()), content);
        }
    }

    private static int indexOf(byte[] within, byte[] wanted) {
        for (int at = 0; at <= within.length - wanted.length; at++) {
            if (Arrays.equals(within, at, at + wanted.length, wanted, 0, wanted.length)) return at;
        }
        throw new AssertionError("not in the archive");
    }

    private static String sha256(byte[] bytes) throws IOException {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IOException(impossible);
        }
    }

    /** Serves the archive at /archive, by range, behind a redirect at /release; /whole ignores ranges. */
    private static HttpServer serve(Archive archive) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/release", exchange -> {
            exchange.getResponseHeaders().add("Location", "/archive");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/archive", exchange -> range(exchange, archive.bytes()));
        server.createContext("/whole", exchange -> send(exchange, 200, archive.bytes()));
        server.start();
        return server;
    }

    private static void range(HttpExchange exchange, byte[] bytes) throws IOException {
        String range = exchange.getRequestHeaders().getFirst("Range");
        if (range == null) {
            send(exchange, 200, bytes);
            return;
        }
        String[] ends = range.substring("bytes=".length()).split("-");
        send(exchange, 206, Arrays.copyOfRange(bytes, Integer.parseInt(ends[0]), Integer.parseInt(ends[1]) + 1));
    }

    private static void send(HttpExchange exchange, int status, byte[] body) throws IOException {
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    private static URI uri(HttpServer server, String path) {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path);
    }

    @Test
    void aLibraryComesOutOfTheZipByItsRange(@TempDir Path folder) throws Exception {
        Archive archive = Archive.make();
        HttpServer server = serve(archive);
        try {
            AtomicLong received = new AtomicLong();
            StreamlineDownload.fetch(uri(server, "/release"), archive.library(), folder, received::set);
            assertArrayEquals(archive.content(), Files.readAllBytes(folder.resolve(NAME)));
            assertEquals(archive.content().length, received.get());
            assertFalse(Files.exists(folder.resolve(NAME + ".download")));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void anyOtherFileIsDropped(@TempDir Path folder) throws Exception {
        Archive archive = Archive.make().expecting("00".repeat(32));
        HttpServer server = serve(archive);
        try {
            IOException refused = assertThrows(IOException.class, () -> StreamlineDownload.fetch(
                    uri(server, "/archive"), archive.library(), folder, received -> { }));
            assertEquals("the file is not the expected one", refused.getMessage());
            assertFalse(Files.exists(folder.resolve(NAME)));
            assertFalse(Files.exists(folder.resolve(NAME + ".download")));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aServerThatSendsTheWholeArchiveIsRefused(@TempDir Path folder) throws Exception {
        Archive archive = Archive.make();
        HttpServer server = serve(archive);
        try {
            IOException refused = assertThrows(IOException.class, () -> StreamlineDownload.fetch(
                    uri(server, "/whole"), archive.library(), folder, received -> { }));
            assertEquals("HTTP 200", refused.getMessage());
            assertFalse(Files.exists(folder.resolve(NAME)));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void thePinnedLibrariesAreWholeAndApart() {
        long total = 0;
        for (StreamlineLibraries.Library library : StreamlineLibraries.ALL) {
            assertTrue(library.packed() > 0 && library.packed() < library.size(), library.name());
            assertEquals(64, library.sha256().length(), library.name());
            total += library.packed();
        }
        assertEquals(5_054_820, total, "what the player downloads");
        assertTrue(StreamlineDownload.ARCHIVE.toString().endsWith("/v2.14.16/streamline-sdk-v2.14.16.zip"));
    }
}
