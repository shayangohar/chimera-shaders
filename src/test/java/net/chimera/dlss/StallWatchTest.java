// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StallWatchTest {
    private static final int SENT = 64;

    /** A server that goes quiet mid-body: the read, which has no timeout of its own, ends as an IOException. */
    @Test
    @Timeout(30)
    void aBodyThatGoesQuietEndsTheRead() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/file", exchange -> {
            exchange.sendResponseHeaders(200, SENT * 2);
            try (OutputStream body = exchange.getResponseBody()) {
                body.write(new byte[SENT]);
                body.flush();
                release.await();
            } catch (InterruptedException | IOException ended) {
                // the test is over
            }
        });
        server.start();
        URI from = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/file");
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpResponse<InputStream> response = client.send(HttpRequest.newBuilder(from).build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            try (StallWatch watch = new StallWatch(Duration.ofMillis(500))) {
                try (InputStream body = response.body()) {
                    assertThrows(IOException.class, () -> {
                        while (body.read() >= 0) watch.progress();
                    });
                }
                assertTrue(watch.stalled());
            }
            assertFalse(Thread.currentThread().isInterrupted(), "the watch clears the interrupt it sent");
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    @Test
    void aBodyThatKeepsArrivingIsLeftAlone() throws InterruptedException {
        try (StallWatch watch = new StallWatch(Duration.ofMillis(1500))) {
            for (int part = 0; part < 20; part++) {
                Thread.sleep(100);
                watch.progress();
            }
            assertFalse(watch.stalled());
        }
        assertFalse(Thread.currentThread().isInterrupted());
    }
}
