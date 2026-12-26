// SPDX-License-Identifier: LGPL-3.0-only
package net.chimera.render;

import com.google.common.base.Throwables;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.function.Consumer;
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
 * pipelines go. The stages compile on pack workers, as a large pack's take half a second. Flywheel's instances and
 * Sable's ships draw with these. Render thread only.
 */
public final class LaneVariants {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");

    /**
     * Compiles the lane's program around a vertex stage, on any thread, and returns what creates the pipeline on the
     * render thread. Either step throws when the program does not build.
     */
    @FunctionalInterface
    public interface Compiler {
        Supplier<? extends RoutedPipeline> compile(VertexVariant variant);
    }

    private final Compiler compiler;
    private final boolean layers;
    private final LoadWait load;
    private final Consumer<GraphicsPipeline> dropped;
    private final Map<Object, Object> made = new HashMap<>();
    private final List<GraphicsPipeline> pipelines = new ArrayList<>();

    LaneVariants(Compiler compiler, LoadWait load) {
        this(compiler, false, load, pipeline -> { });
    }

    /**
     * @param layers {@link #layers()}
     * @param dropped told of each pipeline as it goes
     */
    LaneVariants(Compiler compiler, boolean layers, LoadWait load, Consumer<GraphicsPipeline> dropped) {
        this.compiler = compiler;
        this.layers = layers;
        this.load = load;
        this.dropped = dropped;
    }

    /** Whether the program draws see-through parts a depth layer at a time (DepthLayers). */
    public boolean layers() {
        return layers;
    }

    /** Has the program around {@code variant} compile, once. */
    public void start(Object key, VertexVariant variant) {
        made.computeIfAbsent(key, unused -> compilation(variant));
    }

    /**
     * What {@code make} made of the program built around {@code variant}, or null while a worker still compiles it
     * after the wait {@link LoadWait} allows. A program that does not build is not tried again: every call throws.
     */
    @SuppressWarnings("unchecked")
    public <T> T get(Object key, VertexVariant variant, Function<RoutedPipeline, T> make) {
        start(key, variant);
        Object result = made.get(key);
        if (result instanceof Future<?> compiling) {
            if (!load.done(compiling)) return null;
            result = create(key, (Future<Supplier<? extends RoutedPipeline>>) compiling, make);
            made.put(key, result);
        }
        if (result instanceof Failed failed) throw failed.failure();
        return (T) result;
    }

    private Future<?> compilation(VertexVariant variant) {
        FutureTask<Supplier<? extends RoutedPipeline>> compiling = new FutureTask<>(() -> {
            long start = System.nanoTime();
            Supplier<? extends RoutedPipeline> compiled = compiler.compile(variant);
            LOGGER.debug("[chimera] compiled {} in {} ms", variant,
                    (System.nanoTime() - start) / 1_000_000);
            return compiled;
        });
        PackWorkers.start(compiling);
        return compiling;
    }

    private Object create(Object key, Future<Supplier<? extends RoutedPipeline>> compiled,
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
        // the outer failure names the program, the root one says what is wrong with it
        LOGGER.warn("[chimera] a pack program did not build for {}: {}: {}", key, failure.getMessage(),
                Throwables.getRootCause(failure).toString());
        return new Failed(failure instanceof RuntimeException runtime ? runtime : new IllegalStateException(failure));
    }

    private record Failed(RuntimeException failure) {
    }

    /** Drops every build, freed once the frames drawing with it are done; the next draws build afresh. */
    public void forget() {
        drop(GraphicsPipeline::scheduleCleanUp);
    }

    void cleanUp() {
        drop(GraphicsPipeline::cleanUp);
    }

    /** Frees each pipeline by {@code free}. A compile that has begun runs on, and what it gives is dropped. */
    void drop(Consumer<GraphicsPipeline> free) {
        pipelines.forEach(dropped.andThen(free));
        for (Object each : made.values()) {
            if (each instanceof Future<?> compiling) compiling.cancel(false);
        }
        pipelines.clear();
        made.clear();
    }
}
