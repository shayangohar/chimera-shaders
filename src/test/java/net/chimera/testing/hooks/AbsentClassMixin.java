// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.testing.hooks;

import net.chimera.testing.AbsentClass;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** Adds a method that names a class of a mod that isn't there. */
@Mixin(targets = "net.minecraft.client.renderer.texture.SpriteContents$Ticker")
abstract class AbsentClassMixin {
    @Unique
    public void test$with(AbsentClass absent) {
    }
}
