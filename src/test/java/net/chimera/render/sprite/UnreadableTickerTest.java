// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import net.chimera.testing.AbsentClass;
import net.minecraft.world.inventory.InventoryMenu;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class UnreadableTickerTest {
    @Test
    void aMethodNamingAnAbsentClassKeepsEveryAtlas() throws ReflectiveOperationException {
        new SpriteMixins(Set.of(AbsentClass.class.getName()), "net.chimera.testing.hooks.AbsentClassMixin")
                .run(Unreadable.class);
    }

    static final class Unreadable implements Runnable {
        @Override
        public void run() {
            assertThrows(NoClassDefFoundError.class, () -> new VanillaTickers().foreignMixins());
            assertNull(VanillaTickers.get());
            assertNotNull(VanillaTickers.refusal(InventoryMenu.BLOCK_ATLAS));
        }
    }
}
