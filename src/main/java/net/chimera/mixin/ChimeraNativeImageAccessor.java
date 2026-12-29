// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(NativeImage.class)
public interface ChimeraNativeImageAccessor {
    /** The address of the first pixel; 0 once the image is closed. */
    @Accessor("pixels")
    long chimera$pixels();
}
