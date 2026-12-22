// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import net.chimera.shaderpack.PackEntityIdResolver;
import net.chimera.shaderpack.PackItemIdResolver;
import net.chimera.shaderpack.PackPipelines;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The parts of an entity Iris draws under a name of their own: name tag, fire, ground shadow, worn items. */
final class SwappedIdsTest {
    @TempDir
    Path shaders;

    @AfterEach
    void uninstall() {
        ChimeraEntityBridge.install(null);
        RenderedItemIds.install(null);
    }

    @Test
    void aPartTakesItsOwnEntityIdAndTheEntitysComesBack() throws IOException {
        installEntities("entity.3 = pig\nentity.7 = name_tag\n");
        ChimeraEntityBridge.beginEntity("minecraft:pig", null);
        ChimeraEntityBridge.withEntityId("minecraft:name_tag",
                () -> assertEquals(7, ChimeraEntityBridge.currentEntityId()));
        assertEquals(3, ChimeraEntityBridge.currentEntityId());
        ChimeraEntityBridge.withEntityId("minecraft:entity_shadow", () -> assertEquals(0xFFFF,
                ChimeraEntityBridge.currentEntityId(), "Iris's map default of -1 for an unlisted name, not the pig's"));
        assertThrows(IllegalStateException.class, () -> ChimeraEntityBridge.withEntityId("minecraft:name_tag", () -> {
            throw new IllegalStateException("a broken name tag");
        }));
        assertEquals(3, ChimeraEntityBridge.currentEntityId(), "a draw that throws leaves the entity's id");
    }

    /** Iris falls back to the entity's type for a pack that lists no current_player. */
    @Test
    void aSpecialNameCountsOnlyWhenThePackListsIt() throws IOException {
        PackEntityIdResolver ids = entityIds("entity.2 = current_player\nentity.5 = player zombie_villager\n");
        assertEquals(2, ids.resolveFirst("minecraft:current_player", "minecraft:player"));
        assertEquals(5, ids.resolveFirst("minecraft:zombie_villager_converting", "minecraft:zombie_villager"));
        assertEquals(5, ids.resolveFirst(null, "minecraft:player"), "an ordinary entity has no special name");
    }

    @Test
    void wornArmourAndItsTrimTakeTheirItemIds() throws IOException {
        Files.writeString(shaders.resolve("item.properties"), "item.40 = iron_helmet\nitem.41 = trim_gold\n");
        RenderedItemIds.install(PackItemIdResolver.parse(shaders, Map.of()).resolver());
        RenderedItemIds.withItem("minecraft:iron_helmet", () -> {
            assertEquals(40, RenderedItemIds.current());
            RenderedItemIds.withItem("minecraft:trim_gold", () -> assertEquals(41, RenderedItemIds.current()));
            assertEquals(40, RenderedItemIds.current(), "the armour's id comes back after its trim");
        });
        assertEquals(0, RenderedItemIds.current());
        RenderedItemIds.withItem("minecraft:player_cape",
                () -> assertEquals(PackItemIdResolver.UNMAPPED, RenderedItemIds.current(), "an unlisted name"));
    }

    /** A mod's item renderer can throw, and every later entity draw would then carry the item's ids. */
    @Test
    void anItemDrawThatThrowsLeavesNoIdsBehind() throws IOException {
        installEntities("");
        assertThrows(IllegalStateException.class, () -> RenderedItemIds.withIds(5,
                RenderedItemIds.BLOCK_ITEM_ENTITY_ID, () -> {
                    assertEquals(5, RenderedItemIds.current());
                    assertEquals(1, ChimeraEntityBridge.currentBlockEntityId());
                    throw new IllegalStateException("a broken item renderer");
                }));
        assertEquals(0, RenderedItemIds.current());
        assertEquals(0, ChimeraEntityBridge.currentBlockEntityId());
    }

    private void installEntities(String properties) throws IOException {
        ChimeraEntityBridge.install(new InstalledLanes(null, null, null, null, null, null, null, null, null, null,
                new PackPipelines.PackHand(Map.of()), null, null, null, Map.of(), null, null, null,
                entityIds(properties), true, true, false));
        ChimeraEntityBridge.setEnabled(true);
    }

    private PackEntityIdResolver entityIds(String properties) throws IOException {
        Files.writeString(shaders.resolve("entity.properties"), properties);
        return PackEntityIdResolver.parse(shaders, Map.of()).resolver();
    }
}
