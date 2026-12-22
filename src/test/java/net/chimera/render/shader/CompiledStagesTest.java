// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import com.google.common.util.concurrent.Uninterruptibles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Each stage compiles once per session. The same text with another kind or pack treatment is another
 * module, and past its byte budget the store drops the least recently used modules.
 */
final class CompiledStagesTest {
    @Test
    void compilesEachStageOncePerSession() {
        CompiledStages stages = new CompiledStages(1024);
        AtomicInteger compiles = new AtomicInteger();
        byte[] first = stages.moduleOf(1, true, "void main() {}", () -> compiled(compiles, 7, 4));
        byte[] again = stages.moduleOf(1, true, "void main() {}", () -> compiled(compiles, 9, 4));
        assertArrayEquals(first, again);
        assertEquals(1, compiles.get(), "the same stage was compiled twice");

        stages.moduleOf(0, true, "void main() {}", () -> compiled(compiles, 1, 4));
        stages.moduleOf(1, false, "void main() {}", () -> compiled(compiles, 2, 4));
        assertEquals(3, compiles.get(), "another kind or pack treatment is another module");
        assertEquals("3 new, 1 reused; the session keeps 3 modules, 0.0 MB", stages.report());

        stages.moduleOf(1, true, "void main() {}", () -> compiled(compiles, 7, 4));
        assertEquals(3, compiles.get(), "the next load compiled a stage the session already has");
    }

    /** Parts whose programs share a fragment stage ask for it at once, and it can take half a second. */
    @Test
    @Timeout(20)
    void threadsWantingOneStageShareItsCompile() throws InterruptedException {
        CompiledStages stages = new CompiledStages(1024);
        AtomicInteger compiles = new AtomicInteger();
        CountDownLatch begun = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        List<byte[]> modules = new CopyOnWriteArrayList<>();
        Runnable want = () -> modules.add(stages.moduleOf(1, true, "a", () -> {
            begun.countDown();
            Uninterruptibles.awaitUninterruptibly(finish);
            return compiled(compiles, 7, 4);
        }));
        Thread first = Thread.ofPlatform().start(want);
        begun.await();
        Thread second = Thread.ofPlatform().start(want);
        while (second.getState() != Thread.State.WAITING) Thread.onSpinWait();
        finish.countDown();
        first.join();
        second.join();
        assertEquals(1, compiles.get());
        assertSame(modules.get(0), modules.get(1));
    }

    @Test
    void aFailedCompileKeepsItsOwnErrorAndIsTriedAgain() {
        CompiledStages stages = new CompiledStages(1024);
        IllegalArgumentException error = new IllegalArgumentException("line 3");
        assertSame(error, assertThrows(IllegalArgumentException.class, () -> stages.moduleOf(1, true, "a", () -> {
            throw error;
        })));
        assertEquals(4, stages.moduleOf(1, true, "a", () -> new byte[4]).length);
    }

    @Test
    void dropsTheLeastRecentlyUsedPastItsBudget() {
        CompiledStages stages = new CompiledStages(10);
        AtomicInteger compiles = new AtomicInteger();
        stages.moduleOf(1, true, "a", () -> compiled(compiles, 1, 4));
        stages.moduleOf(1, true, "b", () -> compiled(compiles, 2, 4));
        stages.moduleOf(1, true, "a", () -> compiled(compiles, 1, 4));
        stages.moduleOf(1, true, "c", () -> compiled(compiles, 3, 4));
        assertEquals(3, compiles.get());
        stages.moduleOf(1, true, "a", () -> compiled(compiles, 1, 4));
        assertEquals(3, compiles.get(), "the module used most recently was dropped");
        stages.moduleOf(1, true, "b", () -> compiled(compiles, 2, 4));
        assertEquals(4, compiles.get(), "the least recently used module was kept past the budget");
    }

    private static byte[] compiled(AtomicInteger compiles, int marker, int length) {
        compiles.incrementAndGet();
        byte[] module = new byte[length];
        module[0] = (byte) marker;
        return module;
    }
}
