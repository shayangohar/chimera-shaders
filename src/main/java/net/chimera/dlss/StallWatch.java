// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Interrupts the thread that made it once {@link #progress} has gone uncalled for the limit. An HTTP body read has
 * no timeout of its own, so a download whose connection goes quiet would otherwise wait for ever.
 */
public final class StallWatch implements AutoCloseable {
    private final AtomicLong last = new AtomicLong(System.nanoTime());
    private final Thread watcher;
    private volatile boolean stalled;

    public StallWatch(Duration limit) {
        Thread watched = Thread.currentThread();
        this.watcher = new Thread(() -> {
            try {
                while (System.nanoTime() - last.get() < limit.toNanos()) Thread.sleep(250);
                stalled = true;
                watched.interrupt();
            } catch (InterruptedException closed) {
                // the read finished first
            }
        }, "Chimera download watch");
        this.watcher.setDaemon(true);
        this.watcher.start();
    }

    /** More of the download arrived. */
    public void progress() {
        last.set(System.nanoTime());
    }

    /** Whether the watch ended the read. */
    public boolean stalled() {
        return stalled;
    }

    /** Ends the watch, and clears the interrupt it sent. */
    @Override
    public void close() {
        watcher.interrupt();
        try {
            watcher.join();
        } catch (InterruptedException sent) {
            // the watch's own interrupt, landing as it ends
        }
        if (stalled) Thread.interrupted();
    }
}
