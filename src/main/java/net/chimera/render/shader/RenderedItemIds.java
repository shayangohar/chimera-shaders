// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import it.unimi.dsi.fastutil.objects.Reference2IntMap;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import net.chimera.shaderpack.PackItemIdResolver;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SolidBucketItem;

/**
 * Iris CapturedRenderingState's current rendered item, written into EntityIds.z (Iris iris_Entity.z) while
 * ItemRenderer.render draws it, or an entity's layer draws it worn.
 */
public final class RenderedItemIds {
    /** The blockEntityId Iris sets while a block item renders. */
    static final int BLOCK_ITEM_ENTITY_ID = 1;

    private static PackItemIdResolver items = PackItemIdResolver.empty();
    /** The item.properties ids found so far. */
    private static final Reference2IntMap<Item> FOUND = new Reference2IntOpenHashMap<>();
    private static int current;

    private RenderedItemIds() {}

    public static void install(PackItemIdResolver next) {
        items = next == null ? PackItemIdResolver.empty() : next;
        FOUND.clear();
        current = 0;
    }

    /**
     * As Iris: a block item other than a solid bucket takes its default state's block.properties id, 0 when
     * unmapped; any other item its item.properties id.
     */
    public static int idOf(Item item) {
        if (item == null) return 0;
        if (isBlockItem(item)) {
            int id = ChimeraTerrainPipelines.blockStateId(((BlockItem) item).getBlock().defaultBlockState());
            return id == -1 ? 0 : id;
        }
        if (!FOUND.containsKey(item)) {
            FOUND.put(item, items.renderedItemId(BuiltInRegistries.ITEM.getKey(item).toString()));
        }
        return FOUND.getInt(item);
    }

    /** The blockEntityId while {@code item} draws, {@code otherwise} for any but a block item. */
    public static int blockEntityId(Item item, int otherwise) {
        return isBlockItem(item) ? BLOCK_ITEM_ENTITY_ID : otherwise;
    }

    private static boolean isBlockItem(Item item) {
        return item instanceof BlockItem && !(item instanceof SolidBucketItem);
    }

    public static void withItem(ItemStack stack, Runnable draw) {
        Item item = stack == null ? null : stack.getItem();
        withIds(idOf(item), blockEntityId(item, ChimeraEntityBridge.currentBlockEntityId()), draw);
    }

    /** Draws something worn under its item.properties name; Iris names armour trims and capes too. */
    public static void withItem(String name, Runnable draw) {
        withIds(items.renderedItemId(name), ChimeraEntityBridge.currentBlockEntityId(), draw);
    }

    static void withIds(int itemId, int blockEntityId, Runnable draw) {
        int previousItem = current;
        int previousBlockEntity = ChimeraEntityBridge.replaceBlockEntityId(blockEntityId);
        current = itemId;
        try {
            draw.run();
        } finally {
            current = previousItem;
            ChimeraEntityBridge.replaceBlockEntityId(previousBlockEntity);
        }
    }

    public static int current() {
        return current;
    }
}
