// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ConnectException;
import java.nio.file.AccessDeniedException;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LibraryDownloadTest {
    @Test
    void aDownloadIsDoneOnceMainSaysSo() throws InterruptedException {
        BlockingQueue<Runnable> main = new LinkedBlockingQueue<>();
        AtomicBoolean done = new AtomicBoolean();
        LibraryDownload download = new LibraryDownload("test", 200, received -> received.accept(50));
        assertEquals(LibraryDownload.State.READY, download.state());
        download.start(main::add, () -> done.set(true));
        Runnable end = main.poll(10, TimeUnit.SECONDS);
        assertNotNull(end, "the job's end reaches main");
        assertEquals(LibraryDownload.State.RUNNING, download.state());
        assertEquals(25, download.percent());
        end.run();
        assertEquals(LibraryDownload.State.DONE, download.state());
        assertTrue(done.get());
    }

    @Test
    void aFailedDownloadSaysWhyAndStartsAgain() throws InterruptedException {
        assertEquals("can't reach GitHub", failure(new ConnectException()));
        assertEquals("can't write to the folder", failure(new AccessDeniedException("nvngx_dlss.download")));
        assertEquals("HTTP 404", failure(new IOException("HTTP 404")));
        assertEquals("IllegalStateException", failure(new IllegalStateException()));

        AtomicReference<IOException> fault = new AtomicReference<>(new IOException("HTTP 500"));
        BlockingQueue<Runnable> main = new LinkedBlockingQueue<>();
        LibraryDownload download = new LibraryDownload("test", 1, received -> {
            IOException thrown = fault.getAndSet(null);
            if (thrown != null) throw thrown;
        });
        download.start(main::add, () -> { });
        awaitEnd(download);
        assertEquals(LibraryDownload.State.FAILED, download.state());
        download.start(main::add, () -> { });
        assertNotNull(main.poll(10, TimeUnit.SECONDS), "the second try gets through");
        assertNull(download.failure());
    }

    @Test
    void aRunningDownloadIsNotStartedAgain() throws InterruptedException {
        BlockingQueue<Runnable> main = new LinkedBlockingQueue<>();
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger runs = new AtomicInteger();
        LibraryDownload download = new LibraryDownload("test", 1, received -> {
            runs.incrementAndGet();
            release.await();
        });
        download.start(main::add, () -> { });
        download.start(main::add, () -> { });
        release.countDown();
        assertNotNull(main.poll(10, TimeUnit.SECONDS));
        assertNull(main.poll(200, TimeUnit.MILLISECONDS), "one job, one end");
        assertEquals(1, runs.get());
    }

    private static String failure(Exception thrown) throws InterruptedException {
        LibraryDownload download = new LibraryDownload("test", 1, received -> {
            if (thrown instanceof IOException io) throw io;
            throw (RuntimeException) thrown;
        });
        download.start(Runnable::run, () -> { });
        awaitEnd(download);
        assertEquals(LibraryDownload.State.FAILED, download.state());
        return download.failure();
    }

    private static void awaitEnd(LibraryDownload download) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (download.state() == LibraryDownload.State.RUNNING && System.nanoTime() < deadline) Thread.sleep(5);
    }
}
