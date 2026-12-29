// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.pipeline.RenderTarget;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** A SecurityCraft Frame made the player's screen flip between their view and the camera's. */
final class SecondViewTest {
    private static final class Target extends RenderTarget {
        private Target() {
            super(false);
        }
    }

    private final RenderTarget main = new Target();
    private final RenderTarget camera = new Target();
    private final RenderTarget scaled = new Target();

    @AfterEach
    void forget() {
        SecondView.beginFrame(null);
    }

    @Test
    void aLevelDrawnElsewhereAfterThePlayersIsOne() {
        SecondView.beginFrame(main);
        assertFalse(SecondView.begins(main));
        assertTrue(SecondView.begins(camera));
        assertTrue(SecondView.begins(camera), "each camera of a frame");
        SecondView.beginFrame(main);
        assertFalse(SecondView.begins(main), "the next frame");
    }

    /** RenderScale changes the target as the player's level starts, after the frame has begun. */
    @Test
    void thePlayersLevelDrawsWhereverAModPutsIt() {
        SecondView.beginFrame(main);
        assertFalse(SecondView.begins(scaled));
        assertTrue(SecondView.begins(camera));
    }

    @Test
    void thePlayersLevelDrawsAfterAView() {
        SecondView.beginFrame(main);
        assertFalse(SecondView.begins(camera));
        assertFalse(SecondView.begins(main));
    }
}
