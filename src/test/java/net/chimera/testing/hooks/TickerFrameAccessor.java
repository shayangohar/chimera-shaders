// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.testing.hooks;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Reads and writes a sprite's counter, as a mod may without changing how it ticks. */
@Mixin(targets = "net.minecraft.client.renderer.texture.SpriteContents$Ticker")
public interface TickerFrameAccessor {
    @Accessor("frame")
    int test$frame();

    @Accessor("frame")
    void test$setFrame(int frame);
}
