// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.chimera.render.shader.ChimeraEntityBridge;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;

/** A name tag carries the pack's name_tag id, not its entity's, as in Iris's MixinEntityRenderer. */
@Mixin(EntityRenderer.class)
public abstract class ChimeraEntityRendererMixin {
    @WrapMethod(method = "renderNameTag")
    private void chimera$nameTagId(Entity entity, Component name, PoseStack poses, MultiBufferSource buffers,
                                   int light, float partialTick, Operation<Void> original) {
        ChimeraEntityBridge.withEntityId("minecraft:name_tag",
                () -> original.call(entity, name, poses, buffers, light, partialTick));
    }
}
