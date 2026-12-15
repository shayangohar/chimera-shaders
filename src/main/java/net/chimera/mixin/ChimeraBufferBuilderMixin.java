// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.chimera.render.shader.ChimeraEntityBridge;
import net.chimera.render.shader.RenderedItemIds;
import net.chimera.render.vertex.BulkQuadColor;
import net.chimera.render.vertex.FamilyVertexWriter;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Fills the elements Chimera's family formats add: defaults as each vertex starts, and each polygon once the
 * next vertex starts or the batch is built. No VertexConsumer call fills them, so the builder stops waiting
 * for them.
 */
@Mixin(BufferBuilder.class)
public abstract class ChimeraBufferBuilderMixin {
    @Shadow @Final private ByteBufferBuilder buffer;
    @Shadow private int elementsToFill;

    @Unique
    private FamilyVertexWriter chimera$family;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void chimera$recogniseFamily(ByteBufferBuilder arena, VertexFormat.Mode mode, VertexFormat format,
                                         CallbackInfo callback) {
        chimera$family = FamilyVertexWriter.forBuilder(format, mode);
    }

    /** The host checks the last vertex's pending elements next, so a polygon it closes is complete. */
    @Inject(method = "endLastVertex", at = @At("HEAD"))
    private void chimera$endVertex(CallbackInfo callback) {
        FamilyVertexWriter family = chimera$family;
        if (family == null) return;
        family.fillCompletePolygon(chimera$base(), ChimeraEntityBridge.renderingLevel(),
                ChimeraEntityBridge.tangentsRead());
        elementsToFill &= ~family.ownElements();
    }

    /** The new vertex's bytes are reserved but stale, and the arena may have moved to reserve them. */
    @ModifyReturnValue(method = "beginVertex", at = @At("RETURN"))
    private long chimera$beginVertex(long vertex) {
        FamilyVertexWriter family = chimera$family;
        if (family != null) {
            long base = chimera$base();
            family.fillCompletePolygon(base, ChimeraEntityBridge.renderingLevel(),
                    ChimeraEntityBridge.tangentsRead());
            family.startVertex(base, vertex, ChimeraEntityBridge.currentEntityId(),
                    ChimeraEntityBridge.currentBlockEntityId(), RenderedItemIds.current(),
                    ChimeraEntityBridge.currentOwner());
        }
        return vertex;
    }

    /** A family format takes vanilla's ARGB path, where Reforged's bulk quads pass RGBA (BulkQuadColor). */
    @ModifyVariable(method = "addVertex(FFFIFFIIFFF)V", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private int chimera$bulkColor(int color) {
        return chimera$family == null ? color : BulkQuadColor.forFamily(color);
    }

    @Inject(method = "build", at = @At("HEAD"))
    private void chimera$build(CallbackInfoReturnable<MeshData> callback) {
        FamilyVertexWriter family = chimera$family;
        if (family != null) {
            family.fillCompletePolygon(chimera$base(), ChimeraEntityBridge.renderingLevel(),
                    ChimeraEntityBridge.tangentsRead());
        }
    }

    @Unique
    private long chimera$base() {
        return ((ChimeraByteBufferBuilderAccessor) buffer).chimera$pointer();
    }
}
