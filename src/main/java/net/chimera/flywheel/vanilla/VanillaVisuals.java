// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.vanilla;

import dev.engine_room.flywheel.api.visualization.BlockEntityVisualizer;
import dev.engine_room.flywheel.api.visualization.EntityVisualizer;
import dev.engine_room.flywheel.lib.visualization.SimpleBlockEntityVisualizer;
import dev.engine_room.flywheel.lib.visualization.SimpleEntityVisualizer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import net.chimera.LoadedMods;
import net.chimera.config.ChimeraConfig;
import net.chimera.mixin.ChimeraBlockEntityRenderersAccessor;
import net.chimera.mixin.ChimeraEntityRenderersAccessor;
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
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.ItemEntityRenderer;
import net.minecraft.client.renderer.entity.ItemFrameRenderer;
import net.minecraft.client.renderer.entity.PaintingRenderer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.block.state.properties.WoodType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The game's block entities and entities Chimera draws as instances, as the Vanillin mod does. */
public final class VanillaVisuals {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    private static final Set<ModelLayerLocation> CHESTS = Set.of(ChestVisual.layer(ChestType.SINGLE),
            ChestVisual.layer(ChestType.LEFT), ChestVisual.layer(ChestType.RIGHT));
    /** Mods that add to dropped items from the dispatcher, which every entity shares and many mods hook. */
    private static final List<String> ITEM_MODS = List.of("lootbeams");
    /** Whether a layer's model is {@link Kind#plain}, until the resources change: each look bakes the model anew. */
    private static final Map<ModelLayerLocation, Boolean> PLAIN = new HashMap<>();

    /**
     * @param renderer the game's own, which the visual stands in for
     * @param textures where they lie under {@code textures/entity}; null for those not on a sheet
     * @param layers   the models it draws, each with {@code parts}, those the visual moves
     */
    private record Kind<T extends BlockEntity>(BlockEntityType<T> type, Class<?> renderer, String textures,
                                               Set<ModelLayerLocation> layers, Set<String> parts,
                                               BlockEntityVisualizer<T> visualizer) {
        Kind(BlockEntityType<T> type, Class<?> renderer, String textures, Set<ModelLayerLocation> layers,
             Set<String> parts, SimpleBlockEntityVisualizer.Factory<T> visual) {
            this(type, renderer, textures, layers, parts,
                    new SimpleBlockEntityVisualizer<>(visual, blockEntity -> true));
        }

        /**
         * Whether the game still draws these itself: a mod may have changed the renderer, reshaped its models or
         * brought other textures.
         */
        boolean untouched(Map<BlockEntityType<?>, BlockEntityRenderer<?>> renderers) {
            BlockEntityRenderer<?> now = renderers.get(type);
            return now != null && now.getClass() == renderer && !OtherMixins.injectInto(renderer, Object.class)
                    && layers.stream().allMatch(layer -> PLAIN.computeIfAbsent(layer, this::plain))
                    && !SwappedTextures.of(textures);
        }

        private boolean plain(ModelLayerLocation layer) {
            ModelPart root = Minecraft.getInstance().getEntityModels().bakeLayer(layer);
            return root.getAllParts().allMatch(part -> part.getClass() == ModelPart.class)
                    && parts.stream().allMatch(root::hasChild);
        }
    }

    private static final List<Kind<?>> KINDS = List.of(
            new Kind<>(BlockEntityType.CHEST, ChestRenderer.class, "chest/", CHESTS, ChestVisual.PARTS,
                    ChestVisual::new),
            new Kind<>(BlockEntityType.TRAPPED_CHEST, ChestRenderer.class, "chest/", CHESTS, ChestVisual.PARTS,
                    ChestVisual::new),
            new Kind<>(BlockEntityType.ENDER_CHEST, ChestRenderer.class, "chest/", Set.of(ModelLayers.CHEST),
                    ChestVisual.PARTS, ChestVisual::new),
            new Kind<>(BlockEntityType.SHULKER_BOX, ShulkerBoxRenderer.class, "shulker/",
                    Set.of(ModelLayers.SHULKER), ShulkerBoxVisual.PARTS, ShulkerBoxVisual::new),
            new Kind<>(BlockEntityType.BELL, BellRenderer.class, "bell/", Set.of(ModelLayers.BELL),
                    BellVisual.PARTS, BellVisual::new),
            new Kind<>(BlockEntityType.BED, BedRenderer.class, "bed/",
                    Set.of(ModelLayers.BED_HEAD, ModelLayers.BED_FOOT), Set.of(), BedVisual::new),
            // the game's renderer still runs for the text
            new Kind<>(BlockEntityType.SIGN, SignRenderer.class, "signs/",
                    woods(ModelLayers::createSignModelName), Set.of(),
                    new SimpleBlockEntityVisualizer<>(SignVisual::sign, sign -> false)),
            new Kind<>(BlockEntityType.HANGING_SIGN, HangingSignRenderer.class, "signs/",
                    woods(ModelLayers::createHangingSignModelName), Set.of(),
                    new SimpleBlockEntityVisualizer<>(SignVisual::hanging, sign -> false)),
            new Kind<>(BlockEntityType.LECTERN, LecternRenderer.class, "enchanting_table_book",
                    Set.of(ModelLayers.BOOK), Set.of(), LecternVisual::new),
            new Kind<>(BlockEntityType.DECORATED_POT, DecoratedPotRenderer.class, "decorated_pot/",
                    Set.of(ModelLayers.DECORATED_POT_BASE, ModelLayers.DECORATED_POT_SIDES), Set.of(), PotVisual::new),
            new Kind<>(BlockEntityType.SKULL, SkullBlockRenderer.class, null,
                    Set.copyOf(SkullVisual.LAYERS.values()), Set.of(),
                    new SimpleBlockEntityVisualizer<>(SkullVisual::new, SkullVisual::draws)));

    /**
     * @param renderer the game's own, which the visual stands in for
     * @param mods     those that draw more with it, out of sight of {@link OtherMixins}
     */
    private record EntityKind<T extends Entity>(EntityType<T> type, Class<?> renderer, List<String> mods,
                                                EntityVisualizer<T> visualizer) {
        EntityKind(EntityType<T> type, Class<?> renderer, List<String> mods,
                   SimpleEntityVisualizer.Factory<T> visual) {
            this(type, renderer, mods, new SimpleEntityVisualizer<>(visual, GameEntityVisual::draws));
        }

        /** As {@link Kind#untouched}; what other mods add to every entity is not looked at. */
        boolean untouched(Map<EntityType<?>, EntityRenderer<?>> renderers) {
            EntityRenderer<?> now = renderers.get(type);
            return now != null && now.getClass() == renderer
                    && !OtherMixins.injectInto(renderer, EntityRenderer.class)
                    && mods.stream().allMatch(mod -> LoadedMods.version(mod) == null);
        }
    }

    private static final List<EntityKind<?>> ENTITIES = List.of(
            new EntityKind<>(EntityType.ITEM_FRAME, ItemFrameRenderer.class, List.of(), ItemFrameVisual::new),
            new EntityKind<>(EntityType.GLOW_ITEM_FRAME, ItemFrameRenderer.class, List.of(),
                    ItemFrameVisual::new),
            new EntityKind<>(EntityType.PAINTING, PaintingRenderer.class, List.of(), PaintingVisual::new),
            new EntityKind<>(EntityType.ITEM, ItemEntityRenderer.class, ITEM_MODS, DroppedItemVisual::new));

    /** Takes a visualizer into Flywheel's registry, or out of it when it is not {@code wanted}. */
    public interface Registry {
        <T extends BlockEntity> void place(BlockEntityType<T> type, BlockEntityVisualizer<T> visualizer,
                                           boolean wanted);

        <T extends Entity> void place(EntityType<T> type, EntityVisualizer<T> visualizer, boolean wanted);
    }

    private VanillaVisuals() {
    }

    private static Set<ModelLayerLocation> woods(Function<WoodType, ModelLayerLocation> layer) {
        return WoodType.values().map(layer).collect(Collectors.toSet());
    }

    /** The resources changed, and with them perhaps what draws a block entity. */
    public static void forget() {
        PLAIN.clear();
        SwappedTextures.forget();
    }

    /** Asked as each engine is made, since a resource reload can change what draws a block entity. */
    public static void offer(Registry registry) {
        boolean on = ChimeraConfig.get().flywheelBlockEntities();
        var renderers = ((ChimeraBlockEntityRenderersAccessor) Minecraft.getInstance()
                .getBlockEntityRenderDispatcher()).chimera$renderers();
        for (Kind<?> kind : KINDS) offer(kind, on, renderers, registry);
        var entityRenderers = ((ChimeraEntityRenderersAccessor) Minecraft.getInstance()
                .getEntityRenderDispatcher()).chimera$renderers();
        for (EntityKind<?> kind : ENTITIES) offer(kind, on, entityRenderers, registry);
    }

    private static <T extends Entity> void offer(EntityKind<T> kind, boolean on,
                                                 Map<EntityType<?>, EntityRenderer<?>> renderers,
                                                 Registry registry) {
        registry.place(kind.type, kind.visualizer, on && told(kind.untouched(renderers),
                EntityType.getKey(kind.type)));
    }

    /** {@code untouched}, logging what is not. */
    private static boolean told(boolean untouched, ResourceLocation type) {
        if (!untouched) {
            LOGGER.info("[chimera] {} is not instanced: a mod or resource pack changed how it draws", type);
        }
        return untouched;
    }

    private static <T extends BlockEntity> void offer(Kind<T> kind, boolean on,
                                                      Map<BlockEntityType<?>, BlockEntityRenderer<?>> renderers,
                                                      Registry registry) {
        registry.place(kind.type, kind.visualizer, on && told(kind.untouched(renderers),
                BlockEntityType.getKey(kind.type)));
    }
}
