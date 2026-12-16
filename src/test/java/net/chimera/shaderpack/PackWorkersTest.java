// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PackWorkers must return what a loop over the programs would on any processor count, in input order with the
 * first failure rethrown, and on one or two processors without leaving the calling thread.
 */
final class PackWorkersTest {
    /** A worker may map again, as program planning does; the inner map shares the pool and nothing waits on itself. */
    @Test
    void aWorkerMayMapAgain() {
        List<List<Integer>> results = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> PackWorkers.map(
                List.of(0, 1, 2, 3), value -> PackWorkers.map(List.of(value, value + 10), inner -> inner * 2, 4), 4));
        assertEquals(List.of(List.of(0, 20), List.of(2, 22), List.of(4, 24), List.of(6, 26)), results);
    }

    @Test
    void keepsInputOrder() {
        List<Integer> inputs = IntStream.range(0, 200).boxed().toList();
        Set<String> threads = ConcurrentHashMap.newKeySet();
        List<Integer> squares = PackWorkers.map(inputs, value -> {
            threads.add(Thread.currentThread().getName());
            return value * value;
        }, 4);
        assertEquals(inputs.stream().map(value -> value * value).toList(), squares);
        assertTrue(threads.stream().anyMatch(name -> name.startsWith("Chimera pack worker")),
                "four workers ran nothing on the pool: " + threads);
    }

    @Test
    void rethrowsTheFirstFailureInInputOrder() {
        AtomicInteger worked = new AtomicInteger();
        List<Integer> inputs = IntStream.range(0, 50).boxed().toList();
        IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class,
                () -> PackWorkers.map(inputs, value -> {
                    worked.incrementAndGet();
                    if (value == 7 || value == 30) throw new IllegalArgumentException("input " + value);
                    return value;
                }, 4));
        assertEquals("input 7", thrown.getMessage());
        assertEquals(inputs.size(), worked.get(), "every input is worked before the failure is rethrown");
    }

    @Test
    void staysOnTheCallerWithoutWorkers() {
        Thread caller = Thread.currentThread();
        List<Boolean> onCaller = PackWorkers.map(List.of(1, 2, 3), value -> Thread.currentThread() == caller, 1);
        assertEquals(List.of(true, true, true), onCaller);
    }

    @Test
    void laterRunsWithoutBeingWaitedFor() throws InterruptedException {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        PackWorkers.later(() -> {
            started.countDown();
            try {
                release.await();
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        });
        try {
            assertTrue(started.await(30, TimeUnit.SECONDS));
        } finally {
            release.countDown();
        }
    }
}
