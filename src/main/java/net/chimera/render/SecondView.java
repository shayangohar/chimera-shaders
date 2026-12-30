// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import com.mojang.blaze3d.pipeline.RenderTarget;

/**
 * A mod's second view of the world, such as a SecurityCraft camera's. The mod puts a target of its own in the main
 * one's place and draws the level again, which a pack would draw over the player's screen.
 */
public final class SecondView {
    private static RenderTarget screen;
    private static boolean levelDrawn;

    private SecondView() {}

    /** {@code main} is the main target as the frame begins, before a mod changes it. */
    public static void beginFrame(RenderTarget main) {
        screen = main;
        levelDrawn = false;
    }

    /**
     * Whether the level about to draw to {@code main} is a second view. The frame's first level never is, as a mod
     * may change the target for the player's own view, for a render scale say.
     */
    public static boolean begins(RenderTarget main) {
        if (levelDrawn && main != screen) return true;
        levelDrawn = true;
        return false;
    }
}
