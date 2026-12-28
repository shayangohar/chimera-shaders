// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import net.vulkanmod.compat.render.GuiEntityRenderState;
import net.vulkanmod.compat.render.GuiItemRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * VulkanMod asks after every batch, in the world too, whether the interface left it a state to restore. It drops the
 * answer even when that is none, and so made a new entry each time.
 */
@Mixin(value = {GuiEntityRenderState.class, GuiItemRenderState.class}, remap = false)
public abstract class ChimeraDeferredDrawStateMixin {
    @WrapWithCondition(method = "restoreDeferredDrawState",
            at = @At(value = "INVOKE", target = "Ljava/lang/ThreadLocal;remove()V"))
    private static boolean chimera$onlyAState(ThreadLocal<?> state) {
        return state.get() != null;
    }
}
