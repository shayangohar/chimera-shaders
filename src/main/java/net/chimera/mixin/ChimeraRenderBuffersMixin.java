// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.render.ChimeraShadowCasters;
import net.chimera.render.shader.ChimeraEntityBridge;
import net.chimera.render.shader.FamilyBufferSource;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.OutlineBufferSource;
import net.minecraft.client.renderer.RenderBuffers;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * While the pack renders, the level's buffer sources batch the family lanes apart from the host's. The
 * outline source wraps the same family source, so a glowing entity keeps its pack program; crumbling gets its
 * own, since vanilla ends its batch separately and that must not flush the level's.
 */
@Mixin(RenderBuffers.class)
public abstract class ChimeraRenderBuffersMixin {
    @Shadow @Final private MultiBufferSource.BufferSource bufferSource;
    @Shadow @Final private MultiBufferSource.BufferSource crumblingBufferSource;

    @Unique private FamilyBufferSource chimera$families;
    @Unique private OutlineBufferSource chimera$outlines;
    @Unique private FamilyBufferSource chimera$crumbling;

    @Inject(method = "crumblingBufferSource", at = @At("HEAD"), cancellable = true, require = 1)
    private void chimera$familyCrumbling(CallbackInfoReturnable<MultiBufferSource.BufferSource> callback) {
        if (!ChimeraEntityBridge.routesWorldBuffers()) return;
        if (chimera$crumbling == null) chimera$crumbling = new FamilyBufferSource(crumblingBufferSource, true);
        callback.setReturnValue(chimera$crumbling);
    }

    @Inject(method = "bufferSource", at = @At("HEAD"), cancellable = true, require = 1)
    private void chimera$familyBuffers(CallbackInfoReturnable<MultiBufferSource.BufferSource> callback) {
        // GeckoLib's armour asks here in the shadow pass too, where the level's would hold it past the pass
        MultiBufferSource.BufferSource casters = ChimeraShadowCasters.source();
        if (casters != null) {
            callback.setReturnValue(casters);
        } else if (ChimeraEntityBridge.routesWorldBuffers()) {
            callback.setReturnValue(chimera$families());
        }
    }

    @Inject(method = "outlineBufferSource", at = @At("HEAD"), cancellable = true, require = 1)
    private void chimera$familyOutlines(CallbackInfoReturnable<OutlineBufferSource> callback) {
        if (ChimeraEntityBridge.routesWorldBuffers()) {
            chimera$families();
            callback.setReturnValue(chimera$outlines);
        }
    }

    @Unique
    private FamilyBufferSource chimera$families() {
        if (chimera$families == null) {
            chimera$families = new FamilyBufferSource(bufferSource, true);
            chimera$outlines = new OutlineBufferSource(chimera$families);
        }
        return chimera$families;
    }
}
