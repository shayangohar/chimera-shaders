// SPDX-License-Identifier: LGPL-3.0-only
package net.chimera.render;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import net.chimera.shaderpack.PackPipelines;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A lane's program built again around other vertex stages, each at its first draw and kept until the pack's
 * pipelines go. The Flywheel backend draws its instances with these.
 */
public final class LaneVariants {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    /** Builds the lane's program around a vertex stage; null when the pack's buffers do not attach to it. */
    @FunctionalInterface
    public interface Builder {
        PackPipelines.PackEntity build(PackPipelines.VertexVariant variant);
    }

    private final Builder builder;
    private final Map<Object, Object> made = new HashMap<>();
    private final List<GraphicsPipeline> pipelines = new ArrayList<>();

    LaneVariants(Builder builder) {
        this.builder = variant -> {
            PackPipelines.PackEntity entity = builder.build(variant);
            if (entity != null) pipelines.add(entity.pipeline());
            return entity;
        };
    }

    /**
     * What {@code make} made for {@code key}, on the first call. A failure is thrown then and on every later call, so
     * a program that does not build is not compiled again each frame.
     */
    @SuppressWarnings("unchecked")
    public <T> T get(Object key, Function<Builder, T> make) {
        Object result = made.computeIfAbsent(key, unused -> {
            try {
                return make.apply(builder);
            } catch (RuntimeException failure) {
                LOGGER.warn("[chimera] a pack program did not build for {}: {}", key, failure.toString());
                return new Failed(failure);
            }
        });
        if (result instanceof Failed failed) throw failed.failure();
        return (T) result;
    }

    private record Failed(RuntimeException failure) {
    }

    /** Drops every build, freed once the frames drawing with it are done; the next draws build afresh. */
    public void forget() {
        pipelines.forEach(GraphicsPipeline::scheduleCleanUp);
        pipelines.clear();
        made.clear();
    }

    void cleanUp() {
        pipelines.forEach(GraphicsPipeline::cleanUp);
        pipelines.clear();
        made.clear();
    }
}
