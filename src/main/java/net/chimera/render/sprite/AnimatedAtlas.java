// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

/** What Chimera adds to TextureAtlas. */
public interface AnimatedAtlas {
    /** Lets go of the frames copied to the GPU, after the sprites' images change; the next tick copies them again. */
    void chimera$releaseAnimations();
}
