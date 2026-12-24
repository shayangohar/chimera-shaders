// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.vanilla;

import dev.engine_room.flywheel.api.visualization.BlockEntityVisualizer;
import dev.engine_room.flywheel.lib.visualization.SimpleBlockEntityVisualizer;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import net.chimera.config.ChimeraConfig;
import net.chimera.mixin.ChimeraBlockEntityRenderersAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.blockentity.BedRenderer;
import net.minecraft.client.renderer.blockentity.BellRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.ChestRenderer;
import net.minecraft.client.renderer.blockentity.DecoratedPotRenderer;
import net.minecraft.client.renderer.blockentity.HangingSignRenderer;
import net.minecraft.client.renderer.blockentity.LecternRenderer;
import net.minecraft.client.renderer.blockentity.ShulkerBoxRenderer;
import net.minecraft.client.renderer.blockentity.SignRenderer;
import net.minecraft.client.renderer.blockentity.SkullBlockRenderer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.block.state.properties.WoodType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The game's block entities Chimera draws as instances, as the Vanillin mod does. */
public final class VanillaVisuals {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    private static final Set<ModelLayerLocation> CHESTS = Set.of(ChestVisual.layer(ChestType.SINGLE),
            ChestVisual.layer(ChestType.LEFT), ChestVisual.layer(ChestType.RIGHT));

    /**
     * @param renderer the game's own, which the visual stands in for
     * @param layers   the models it draws, each with {@code parts}, those the visual moves
     */
    private record Kind<T extends BlockEntity>(BlockEntityType<T> type, Class<?> renderer,
                                               Set<ModelLayerLocation> layers, Set<String> parts,
                                               BlockEntityVisualizer<T> visualizer) {
        Kind(BlockEntityType<T> type, Class<?> renderer, Set<ModelLayerLocation> layers, Set<String> parts,
             SimpleBlockEntityVisualizer.Factory<T> visual) {
            this(type, renderer, layers, parts, new SimpleBlockEntityVisualizer<>(visual, blockEntity -> true));
        }

        /** Whether the game still draws these itself: a mod may have changed the renderer, or reshaped its models. */
        boolean untouched(Map<BlockEntityType<?>, BlockEntityRenderer<?>> renderers) {
            BlockEntityRenderer<?> now = renderers.get(type);
            return now != null && now.getClass() == renderer && !OtherMixins.injectInto(renderer)
                    && layers.stream().allMatch(this::plain);
        }

        private boolean plain(ModelLayerLocation layer) {
            ModelPart root = Minecraft.getInstance().getEntityModels().bakeLayer(layer);
            return root.getAllParts().allMatch(part -> part.getClass() == ModelPart.class)
                    && parts.stream().allMatch(root::hasChild);
        }
    }

    private static final List<Kind<?>> KINDS = List.of(
            new Kind<>(BlockEntityType.CHEST, ChestRenderer.class, CHESTS, ChestVisual.PARTS, ChestVisual::new),
            new Kind<>(BlockEntityType.TRAPPED_CHEST, ChestRenderer.class, CHESTS, ChestVisual.PARTS,
                    ChestVisual::new),
            new Kind<>(BlockEntityType.ENDER_CHEST, ChestRenderer.class, Set.of(ModelLayers.CHEST),
                    ChestVisual.PARTS, ChestVisual::new),
            new Kind<>(BlockEntityType.SHULKER_BOX, ShulkerBoxRenderer.class, Set.of(ModelLayers.SHULKER),
                    ShulkerBoxVisual.PARTS, ShulkerBoxVisual::new),
            new Kind<>(BlockEntityType.BELL, BellRenderer.class, Set.of(ModelLayers.BELL), BellVisual.PARTS,
                    BellVisual::new),
            new Kind<>(BlockEntityType.BED, BedRenderer.class, Set.of(ModelLayers.BED_HEAD, ModelLayers.BED_FOOT),
                    Set.of(), BedVisual::new),
            // the game's renderer still runs for the text
            new Kind<>(BlockEntityType.SIGN, SignRenderer.class, woods(ModelLayers::createSignModelName), Set.of(),
                    new SimpleBlockEntityVisualizer<>(SignVisual::sign, sign -> false)),
            new Kind<>(BlockEntityType.HANGING_SIGN, HangingSignRenderer.class,
                    woods(ModelLayers::createHangingSignModelName), Set.of(),
                    new SimpleBlockEntityVisualizer<>(SignVisual::hanging, sign -> false)),
            new Kind<>(BlockEntityType.LECTERN, LecternRenderer.class, Set.of(ModelLayers.BOOK), Set.of(),
                    LecternVisual::new),
            new Kind<>(BlockEntityType.DECORATED_POT, DecoratedPotRenderer.class,
                    Set.of(ModelLayers.DECORATED_POT_BASE, ModelLayers.DECORATED_POT_SIDES), Set.of(), PotVisual::new),
            new Kind<>(BlockEntityType.SKULL, SkullBlockRenderer.class, Set.copyOf(SkullVisual.LAYERS.values()),
                    Set.of(), new SimpleBlockEntityVisualizer<>(SkullVisual::new, SkullVisual::draws)));

    /** Takes a visualizer into Flywheel's registry, or out of it when it is not {@code wanted}. */
    public interface Registry {
        <T extends BlockEntity> void place(BlockEntityType<T> type, BlockEntityVisualizer<T> visualizer,
                                           boolean wanted);
    }

    private VanillaVisuals() {
    }

    private static Set<ModelLayerLocation> woods(Function<WoodType, ModelLayerLocation> layer) {
        return WoodType.values().map(layer).collect(Collectors.toSet());
    }

    /** Asked as each engine is made, since a resource reload can change what draws a block entity. */
    public static void offer(Registry registry) {
        boolean on = ChimeraConfig.get().flywheelBlockEntities();
        var renderers = ((ChimeraBlockEntityRenderersAccessor) Minecraft.getInstance()
                .getBlockEntityRenderDispatcher()).chimera$renderers();
        for (Kind<?> kind : KINDS) offer(kind, on, renderers, registry);
    }

    private static <T extends BlockEntity> void offer(Kind<T> kind, boolean on,
                                                      Map<BlockEntityType<?>, BlockEntityRenderer<?>> renderers,
                                                      Registry registry) {
        boolean wanted = on && kind.untouched(renderers);
        if (on && !wanted) {
            LOGGER.info("[chimera] {} is not instanced: a mod or resource pack changed how it draws",
                    BlockEntityType.getKey(kind.type));
        }
        registry.place(kind.type, kind.visualizer, wanted);
    }
}
