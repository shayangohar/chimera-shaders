// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import com.google.common.util.concurrent.Uninterruptibles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/** Pipeline variants made on workers: each is created once and handed to one owner, or never created. */
@Timeout(20)
final class EarlyVariantsTest {
    /** The keys that wait for {@link #finish}; "a" and "b" occupy both workers. */
    private static final List<String> SLOW = List.of("a", "b");

    private final Map<String, Thread> creators = new ConcurrentHashMap<>();
    private final CountDownLatch begun = new CountDownLatch(SLOW.size());
    private final CountDownLatch finish = new CountDownLatch(1);
    /** Both busy workers have been told to end. */
    private final CountDownLatch stopping = new CountDownLatch(SLOW.size());
    private final EarlyVariants<String> variants = new EarlyVariants<>(this::create);

    private long create(String key) {
        assertNull(creators.put(key, Thread.currentThread()), key + " was created twice");
        if (SLOW.contains(key)) {
            begun.countDown();
            awaitAsDriver();
        }
        if (key.equals("broken")) throw new IllegalStateException("the driver refused it");
        return key.charAt(0);
    }

    /** Waits for {@link #finish} as a driver call would, which an interrupt does not end. */
    private void awaitAsDriver() {
        try {
            finish.await();
        } catch (InterruptedException ended) {
            stopping.countDown();
            Uninterruptibles.awaitUninterruptibly(finish);
        }
    }

    @AfterEach
    void end() {
        finish.countDown();
        variants.stop(variants::take);
    }

    @Test
    void aDrawWaitsForAVariantAWorkerHasBegun() throws InterruptedException {
        occupyWorkers();
        new Thread(finish::countDown).start();
        assertEquals('a', variants.take("a"));
        assertNotEquals(Thread.currentThread(), creators.get("a"));
        assertNull(variants.take("a"), "the pipeline owns it now");
    }

    @Test
    void aDrawCreatesAVariantStillQueued() throws InterruptedException {
        occupyWorkers();
        variants.request("c");
        assertEquals('c', variants.take("c"), "without waiting for the busy workers");
        assertSame(Thread.currentThread(), creators.get("c"));
    }

    @Test
    void aDrawThatCanWaitIsToldWhenItsVariantIsReady() throws InterruptedException {
        assertFalse(variants.ready("a"), "asking requests it");
        variants.request("b");
        begun.await();
        assertFalse(variants.ready("a"));
        finish.countDown();
        while (!variants.ready("a")) Thread.onSpinWait();
        assertEquals('a', variants.take("a"));
        assertNotEquals(Thread.currentThread(), creators.get("a"));
    }

    @Test
    void anUnknownOrBrokenVariantIsLeftToTheDraw() {
        assertNull(variants.take("never requested"));
        variants.request("broken");
        assertNull(variants.take("broken"));
    }

    @Test
    void stoppingKeepsWhatBeganAndDropsTheRest() throws InterruptedException {
        occupyWorkers();
        variants.request("a");
        variants.request("c");
        // only once the workers are ending, or a free one would begin "c"
        new Thread(() -> {
            Uninterruptibles.awaitUninterruptibly(stopping);
            finish.countDown();
        }).start();
        List<Long> kept = new ArrayList<>();
        variants.stop(key -> kept.add(variants.take(key)));
        assertEquals(List.of((long) 'a', (long) 'b'), kept.stream().sorted().toList());
        assertNull(creators.get("c"));

        variants.request("d");
        assertEquals('d', variants.take("d"), "the next session's");
    }

    private void occupyWorkers() throws InterruptedException {
        SLOW.forEach(variants::request);
        begun.await();
    }
}
