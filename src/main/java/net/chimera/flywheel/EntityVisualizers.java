// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.visual.EntityVisual;
import dev.engine_room.flywheel.api.visualization.EntityVisualizer;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import dev.engine_room.flywheel.api.visualization.VisualizerRegistry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;

/**
 * Flywheel gives block entity, entity and effect visuals one context, so an engine cannot tell whose instances it
 * holds. Each entity type's visualizer is wrapped to hand its visuals the engine's entity context instead, so their
 * instances follow the pack's entity rules, as the entity's own renderer would.
 */
final class EntityVisualizers {
    private EntityVisualizers() {
    }

    /** Wraps every entity type's visualizer once; run as an engine is made, after mods have set theirs. */
    static void wrapAll() {
        for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE) wrap(type);
    }

    private static <T extends Entity> void wrap(EntityType<T> type) {
        EntityVisualizer<? super T> visualizer = VisualizerRegistry.getVisualizer(type);
        if (visualizer == null || visualizer instanceof Owned<?>) return;
        VisualizerRegistry.setVisualizer(type, owned(visualizer));
    }

    /** {@code inner}, given its engine's entity context; another backend's context passes unchanged. */
    static <T extends Entity> EntityVisualizer<T> owned(EntityVisualizer<T> inner) {
        return new Owned<>(inner);
    }

    private record Owned<T extends Entity>(EntityVisualizer<T> inner) implements EntityVisualizer<T> {
        @Override
        public EntityVisual<? super T> createVisual(VisualizationContext context, T entity, float partialTick) {
            return inner.createVisual(FlywheelEngine.forEntity(context), entity, partialTick);
        }

        @Override
        public boolean skipVanillaRender(T entity) {
            return inner.skipVanillaRender(entity);
        }
    }
}
