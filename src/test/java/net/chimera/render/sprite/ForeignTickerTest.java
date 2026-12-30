// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import net.minecraft.world.inventory.InventoryMenu;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

final class ForeignTickerTest {
    private static final String MIXIN = "net.chimera.testing.hooks.SpriteTickerMixin";

    @Test
    void anUnknownHookInTheTickerKeepsEveryAtlas() throws ReflectiveOperationException {
        new SpriteMixins(MIXIN).run(Hooked.class);
    }

    static final class Hooked implements Runnable {
        @Override
        public void run() {
            assertNull(VanillaTickers.get());
            assertEquals(MIXIN, VanillaTickers.refusal(InventoryMenu.BLOCK_ATLAS));
        }
    }
}
