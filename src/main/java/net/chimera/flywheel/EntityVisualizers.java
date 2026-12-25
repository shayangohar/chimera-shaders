// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.visual.BlockEntityVisual;
import dev.engine_room.flywheel.api.visual.EntityVisual;
import dev.engine_room.flywheel.api.visualization.BlockEntityVisualizer;
import dev.engine_room.flywheel.api.visualization.EntityVisualizer;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import dev.engine_room.flywheel.api.visualization.VisualizerRegistry;
import net.chimera.flywheel.vanilla.VanillaVisuals;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;

/** Gives each visual its owner's context. Other backends and a contraption's embedded children keep theirs. */
final class EntityVisualizers {
    /** Leaves alone a type another mod has a visualizer for. */
    private static final VanillaVisuals.Registry REGISTRY = new VanillaVisuals.Registry() {
        @Override
        public <T extends BlockEntity> void place(BlockEntityType<T> type, BlockEntityVisualizer<T> visualizer,
                                                  boolean wanted) {
            BlockEntityVisualizer<?> now = VisualizerRegistry.getVisualizer(type);
            if (now instanceof OwnedBlock<?> owned) now = owned.inner();
            if (now == (wanted ? null : visualizer)) {
                VisualizerRegistry.setVisualizer(type, wanted ? visualizer : null);
            }
        }

        @Override
        public <T extends Entity> void place(EntityType<T> type, EntityVisualizer<T> visualizer, boolean wanted) {
            EntityVisualizer<?> now = VisualizerRegistry.getVisualizer(type);
            if (now instanceof Owned<?> owned) now = owned.inner();
            if (now == (wanted ? null : visualizer)) {
                VisualizerRegistry.setVisualizer(type, wanted ? visualizer : null);
            }
        }
    };

    private EntityVisualizers() {
    }

    /** Wraps each visualizer once as an engine is made, after mods have set theirs. */
    static void wrapAll() {
        VanillaVisuals.offer(REGISTRY);
        for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE) wrap(type);
        for (BlockEntityType<?> type : BuiltInRegistries.BLOCK_ENTITY_TYPE) wrap(type);
    }

    private static <T extends Entity> void wrap(EntityType<T> type) {
        EntityVisualizer<? super T> visualizer = VisualizerRegistry.getVisualizer(type);
        if (visualizer == null || visualizer instanceof Owned<?>) return;
        String name = BuiltInRegistries.ENTITY_TYPE.getKey(type).toString();
        VisualizerRegistry.setVisualizer(type, new Owned<>(visualizer, name));
    }

    private static <T extends BlockEntity> void wrap(BlockEntityType<T> type) {
        BlockEntityVisualizer<? super T> visualizer = VisualizerRegistry.getVisualizer(type);
        if (visualizer == null || visualizer instanceof OwnedBlock<?>) return;
        VisualizerRegistry.setVisualizer(type, new OwnedBlock<>(visualizer));
    }

    record Owned<T extends Entity>(EntityVisualizer<T> inner, String name) implements EntityVisualizer<T> {
        @Override
        public EntityVisual<? super T> createVisual(VisualizationContext context, T entity, float partialTick) {
            if (context instanceof FlywheelEngine.Context level) context = level.forEntity(name);
            return inner.createVisual(context, entity, partialTick);
        }

        @Override
        public boolean skipVanillaRender(T entity) {
            return inner.skipVanillaRender(entity);
        }
    }

    record OwnedBlock<T extends BlockEntity>(BlockEntityVisualizer<T> inner) implements BlockEntityVisualizer<T> {
        @Override
        public BlockEntityVisual<? super T> createVisual(VisualizationContext context, T block, float partialTick) {
            int state = Block.getId(block.getBlockState());
            if (context instanceof FlywheelEngine.Context level) context = level.forBlockEntity(state);
            else if (context instanceof Embedding structure) context = structure.forBlockEntity(state);
            return inner.createVisual(context, block, partialTick);
        }

        @Override
        public boolean skipVanillaRender(T block) {
            return inner.skipVanillaRender(block);
        }
    }
}
