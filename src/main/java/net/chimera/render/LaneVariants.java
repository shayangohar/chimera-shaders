// SPDX-License-Identifier: LGPL-3.0-only
package net.chimera.render;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import net.chimera.shaderpack.PackPipelines;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;

/**
 * A lane's program built again around other vertex stages, each at its first draw and kept until the pack's
 * pipelines go. The Flywheel backend draws its instances with these.
 */
public final class LaneVariants {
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

    /** What {@code make} made for {@code key}, on the first call; a failure is thrown, and tried again next call. */
    @SuppressWarnings("unchecked")
    public <T> T get(Object key, Function<Builder, T> make) {
        return (T) made.computeIfAbsent(key, unused -> make.apply(builder));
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
