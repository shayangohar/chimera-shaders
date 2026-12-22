// SPDX-License-Identifier: LGPL-3.0-only
package net.chimera.render;

import com.google.common.util.concurrent.Uninterruptibles;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.Supplier;
import net.chimera.shaderpack.PackPipelines.RoutedPipeline;
import net.chimera.shaderpack.PackPipelines.VertexVariant;
import net.chimera.shaderpack.PackWorkers;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A lane's program built again around other vertex stages, each asked for at its first draw and kept until the pack's
 * pipelines go. The stages compile on pack workers, as a large pack's take half a second. The Flywheel backend draws
 * its instances with these. Render thread only.
 */
public final class LaneVariants {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");

    /**
     * Compiles the lane's program around a vertex stage, on any thread, and returns what creates the pipeline on the
     * render thread. Either step throws when the program does not build.
     */
    @FunctionalInterface
    public interface Compiler {
        Supplier<RoutedPipeline> compile(VertexVariant variant);
    }

    private final Compiler compiler;
    private final Map<Object, Object> made = new HashMap<>();
    private final List<GraphicsPipeline> pipelines = new ArrayList<>();

    LaneVariants(Compiler compiler) {
        this.compiler = compiler;
    }

    /**
     * What {@code make} made of the program built around {@code variant}, or null while a worker compiles it, which
     * this waits for up to {@code patience} nanoseconds. A failure is thrown once known and on every later call, so
     * a program that does not build is not compiled again each frame.
     */
    @SuppressWarnings("unchecked")
    public <T> T get(Object key, Supplier<VertexVariant> variant, long patience, Function<RoutedPipeline, T> make) {
        Object result = made.computeIfAbsent(key, unused -> compilation(variant.get()));
        if (result instanceof Future<?> compiling) {
            if (!finished(compiling, patience)) return null;
            result = create(key, (Future<Supplier<RoutedPipeline>>) compiling, make);
            made.put(key, result);
        }
        if (result instanceof Failed failed) throw failed.failure();
        return (T) result;
    }

    private Future<Supplier<RoutedPipeline>> compilation(VertexVariant variant) {
        FutureTask<Supplier<RoutedPipeline>> compiling = new FutureTask<>(() -> {
            long start = System.nanoTime();
            Supplier<RoutedPipeline> compiled = compiler.compile(variant);
            LOGGER.debug("[chimera] flywheel: compiled {} in {} ms", variant,
                    (System.nanoTime() - start) / 1_000_000);
            return compiled;
        });
        PackWorkers.start(compiling);
        return compiling;
    }

    private static boolean finished(Future<?> compiling, long patience) {
        if (patience > 0) {
            try {
                Uninterruptibles.getUninterruptibly(compiling, patience, TimeUnit.NANOSECONDS);
            } catch (ExecutionException | TimeoutException unfinished) {
                // a failure is told when the pipeline is created
            }
        }
        return compiling.isDone();
    }

    private Object create(Object key, Future<Supplier<RoutedPipeline>> compiled,
                          Function<RoutedPipeline, ?> make) {
        try {
            RoutedPipeline built = compiled.get().get();
            pipelines.add(built.pipeline());
            return make.apply(built);
        } catch (ExecutionException failure) {
            return failed(key, failure.getCause());
        } catch (InterruptedException | RuntimeException failure) {
            return failed(key, failure);
        }
    }

    private static Failed failed(Object key, Throwable failure) {
        LOGGER.warn("[chimera] a pack program did not build for {}: {}", key, failure.toString());
        return new Failed(failure instanceof RuntimeException runtime ? runtime : new IllegalStateException(failure));
    }

    private record Failed(RuntimeException failure) {
    }

    /** Drops every build, freed once the frames drawing with it are done; the next draws build afresh. */
    public void forget() {
        pipelines.forEach(GraphicsPipeline::scheduleCleanUp);
        clear();
    }

    void cleanUp() {
        pipelines.forEach(GraphicsPipeline::cleanUp);
        clear();
    }

    /** A compile that has begun runs on, and what it gives is dropped. */
    private void clear() {
        for (Object each : made.values()) {
            if (each instanceof Future<?> compiling) compiling.cancel(false);
        }
        pipelines.clear();
        made.clear();
    }
}
