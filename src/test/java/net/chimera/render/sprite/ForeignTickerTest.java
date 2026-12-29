// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class ForeignTickerTest {
    private static final String MIXIN = "net.chimera.testing.hooks.SpriteTickerMixin";

    @Test
    void anotherModsHookInTheTickerIsFound() throws ReflectiveOperationException {
        new SpriteMixins(MIXIN).run(Hooked.class);
    }

    static final class Hooked implements Runnable {
        @Override
        public void run() {
            try {
                assertEquals(MIXIN, new VanillaTickers().foreignMixin());
            } catch (ReflectiveOperationException failure) {
                throw new AssertionError(failure);
            }
        }
    }
}
