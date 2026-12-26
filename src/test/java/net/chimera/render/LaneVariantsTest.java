// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import com.google.common.util.concurrent.Uninterruptibles;
import net.chimera.shaderpack.GeometryOutputPlan;
import net.chimera.shaderpack.PackPipelines.RoutedPipeline;
import net.chimera.shaderpack.ProgramImageBindingManifest;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** A lane's other builds compile off the render thread, which creates each once and never waits for one. */
@Timeout(20)
final class LaneVariantsTest {
    private final CountDownLatch finish = new CountDownLatch(1);
    private final List<Thread> compiled = new CopyOnWriteArrayList<>();
    private final List<Thread> created = new CopyOnWriteArrayList<>();
    /** Closed until a test opens a load. */
    private final LoadWait load = new LoadWait(() -> true);
    private final LaneVariants variants = new LaneVariants(variant -> {
        compiled.add(Thread.currentThread());
        Uninterruptibles.awaitUninterruptibly(finish);
        return create();
    }, load);

    /** Without a device there is no pipeline behind it. */
    private record Built() implements RoutedPipeline {
        @Override
        public GraphicsPipeline pipeline() {
            return null;
        }

        @Override
        public GeometryOutputPlan outputPlan() {
            return null;
        }

        @Override
        public ProgramImageBindingManifest imageBindings() {
            return null;
        }
    }

    private Supplier<RoutedPipeline> create() {
        return () -> {
            created.add(Thread.currentThread());
            return new Built();
        };
    }

    private static String ask(LaneVariants variants) {
        return variants.get("key", null, built -> "made of " + built);
    }

    private static String await(LaneVariants variants) {
        String made = ask(variants);
        while (made == null) {
            Thread.onSpinWait();
            made = ask(variants);
        }
        return made;
    }

    @AfterEach
    void end() {
        finish.countDown();
    }

    @Test
    void aDrawIsNotHeldUpByTheCompile() {
        assertNull(ask(variants));
        assertNull(ask(variants), "still compiling");
        finish.countDown();
        assertEquals("made of Built[]", await(variants));
        assertSame(await(variants), await(variants), "kept for later draws");
        assertEquals(1, compiled.size());
        assertNotEquals(Thread.currentThread(), compiled.get(0));
        assertEquals(List.of(Thread.currentThread()), created);
    }

    @Test
    void aLoadWaitsForTheCompileButNotForEver() {
        load.begin();
        load.spent(LoadWait.LIMIT_NANOS - 1_000_000);
        assertNull(ask(variants), "out of patience");
        assertEquals(0, load.left(), "the wait counts");
        load.begin();
        new Thread(finish::countDown).start();
        assertEquals("made of Built[]", ask(variants));
        assertEquals(1, compiled.size());
    }

    @Test
    void whatWasStartedIsNotCompiledAgain() {
        variants.start("key", null);
        variants.start("key", null);
        finish.countDown();
        assertEquals("made of Built[]", await(variants));
        assertEquals(1, compiled.size());
    }

    @Test
    void waitingForAProgramThatDoesNotCompileThrowsItsFailure() {
        LaneVariants broken = new LaneVariants(variant -> {
            throw new IllegalStateException("no such varying");
        }, load);
        load.begin();
        assertEquals("no such varying",
                assertThrows(IllegalStateException.class, () -> ask(broken)).getMessage());
    }

    @Test
    void aProgramThatDoesNotCompileIsTriedOnce() {
        LaneVariants broken = new LaneVariants(variant -> {
            compiled.add(Thread.currentThread());
            throw new IllegalStateException("no such varying");
        }, load);
        for (int i = 0; i < 2; i++) {
            assertEquals("no such varying",
                    assertThrows(IllegalStateException.class, () -> await(broken)).getMessage());
        }
        assertEquals(1, compiled.size());
    }

    @Test
    void aProgramThatDoesNotCreateIsTriedOnce() {
        LaneVariants broken = new LaneVariants(variant -> () -> {
            created.add(Thread.currentThread());
            throw new IllegalStateException("the buffers did not attach");
        }, load);
        for (int i = 0; i < 2; i++) assertThrows(IllegalStateException.class, () -> await(broken));
        assertEquals(1, created.size());
    }

    /** What was kept for a pipeline, such as the images it binds, goes with it. */
    @Test
    void eachPipelineThatGoesIsToldOnce() {
        List<GraphicsPipeline> dropped = new ArrayList<>();
        LaneVariants told = new LaneVariants(variant -> create(), false, load, dropped::add);
        await(told);
        told.drop(pipeline -> { });
        assertEquals(1, dropped.size());
        told.drop(pipeline -> { });
        assertEquals(1, dropped.size());
    }

    @Test
    void forgettingDropsACompileUnderWay() {
        assertNull(ask(variants));
        while (compiled.isEmpty()) Thread.onSpinWait();
        variants.forget();
        finish.countDown();
        assertEquals("made of Built[]", await(variants));
        assertEquals(2, compiled.size(), "the shaders may have changed since");
        assertEquals(1, created.size());
    }
}
