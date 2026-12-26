// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.render.HiddenSection;
import net.vulkanmod.render.chunk.RenderSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** What the main view last saw of the section; one moved elsewhere keeps a wrong answer, which only costs time. */
@Mixin(value = RenderSection.class, remap = false)
public abstract class ChimeraRenderSectionMixin implements HiddenSection {
    @Unique private int chimera$lastSeen;

    @Override
    public int chimera$lastSeen() {
        return chimera$lastSeen;
    }

    @Override
    public void chimera$setLastSeen(int frame) {
        chimera$lastSeen = frame;
    }
}
