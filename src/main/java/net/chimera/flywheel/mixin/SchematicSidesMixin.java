// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Cancellable;
import java.util.Set;
import net.chimera.render.ChimeraRenderer;
import net.chimera.render.shader.ChimeraEntityBridge;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Leaves out the see-through sides of a schematic's box, and the Schematic and Quill's, under a pack that would fill
 * them in and hide what they surround. The edges stay. Iris draws them filled.
 */
@Pseudo
@Mixin(targets = "net.createmod.catnip.outliner.AABBOutline", remap = false)
abstract class SchematicSidesMixin {
    /** Create's textures for these sides, plain and pointed at. */
    @Unique
    private static final Set<String> CHIMERA$SIDES = Set.of("create:textures/special/checkerboard.png",
            "create:textures/special/highlighted_checkerboard.png");

    @WrapOperation(method = "renderBoxFace", at = @At(value = "INVOKE",
            target = "Lnet/createmod/catnip/render/PonderRenderTypes;outlineTranslucent("
                    + "Lnet/minecraft/resources/ResourceLocation;Z)Lnet/minecraft/client/renderer/RenderType;"))
    private RenderType chimera$leaveOut(ResourceLocation texture, boolean cull, Operation<RenderType> original,
                                        @Cancellable CallbackInfo callback) {
        if (CHIMERA$SIDES.contains(texture.toString()) && ChimeraEntityBridge.renderingLevel()
                && ChimeraRenderer.packFillsSeeThroughEntities()) {
            callback.cancel();
        }
        return original.call(texture, cull);
    }
}
