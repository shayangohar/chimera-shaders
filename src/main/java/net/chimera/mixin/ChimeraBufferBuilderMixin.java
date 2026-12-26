// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.util.List;
import net.chimera.render.shader.ChimeraEntityBridge;
import net.chimera.render.shader.RenderedItemIds;
import net.chimera.render.vertex.BulkQuadColor;
import net.chimera.render.vertex.FamilyVertexWriter;
import net.chimera.render.vertex.ModelShape;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.vulkanmod.vulkan.util.ColorUtil;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Fills the elements Chimera's family formats add: defaults as each vertex starts, and each polygon as the host
 * ends its last vertex, before the next starts or the batch is built. No VertexConsumer call fills them, so the
 * builder stops waiting for them.
 */
@Mixin(BufferBuilder.class)
public abstract class ChimeraBufferBuilderMixin implements ModelShape.Sink {
    @Shadow @Final private ByteBufferBuilder buffer;
    @Shadow @Final private int vertexSize;
    @Shadow private int elementsToFill;
    @Shadow private int vertices;
    @Shadow private long vertexPointer;

    @Unique
    private FamilyVertexWriter chimera$family;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void chimera$recogniseFamily(ByteBufferBuilder arena, VertexFormat.Mode mode, VertexFormat format,
                                         CallbackInfo callback) {
        chimera$family = FamilyVertexWriter.forBuilder(format, mode);
    }

    /** The host checks the last vertex's pending elements next, so a polygon it closed is complete. */
    @Inject(method = "endLastVertex", at = @At("HEAD"))
    private void chimera$endVertex(CallbackInfo callback) {
        FamilyVertexWriter family = chimera$family;
        if (family == null) return;
        // the pass is sampled only after a vertex that closed a polygon, one in four of a quad's
        if (family.polygonComplete()) {
            // a terrain program may read the tangent where no entity's does
            family.fillCompletePolygon(chimera$base(), ChimeraEntityBridge.renderingLevel(),
                    family.writesBlocks() || ChimeraEntityBridge.tangentsRead());
        }
        elementsToFill &= ~family.ownElements();
    }

    /** The new vertex's bytes are reserved but stale, and the arena may have moved to reserve them. */
    @ModifyReturnValue(method = "beginVertex", at = @At("RETURN"))
    private long chimera$beginVertex(long vertex) {
        FamilyVertexWriter family = chimera$family;
        if (family != null) {
            family.startVertex(chimera$base(), vertex, ChimeraEntityBridge.currentEntityId(),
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

    /** The level's builders are written on the render thread alone. */
    @Unique
    private static final ModelShape.Draw chimera$draw = new ModelShape.Draw();

    /** In the level only: elsewhere the vertices keep the normals they are written with. */
    @Override
    public boolean chimera$shapes(List<?> shapes, int colour, PoseStack.Pose pose, TextureAtlasSprite sprite,
                                  int light, int overlay) {
        FamilyVertexWriter family = chimera$family;
        // a pose flat along an axis has no normals to turn by
        if (family == null || !ChimeraEntityBridge.renderingLevel() || pose.pose().determinant3x3() == 0) return false;
        int count = 0;
        for (Object holder : shapes) {
            ModelShape shape = ((ModelShape.Holder) holder).chimera$shape();
            if (shape == null) return false;
            count += shape.vertices();
        }
        if (count == 0) return true;
        ensureBuilding();
        endLastVertex();
        if (!family.takesShapes()) return false;
        ModelShape.Draw draw = chimera$draw;
        draw.place(pose, sprite, ColorUtil.RGBA.fromArgb32(colour), overlay, light);
        draw.own(FamilyVertexWriter.ids(ChimeraEntityBridge.currentEntityId(),
                        ChimeraEntityBridge.currentBlockEntityId(), RenderedItemIds.current()),
                ChimeraEntityBridge.tangentsRead(), family.moves(), ChimeraEntityBridge.currentOwner());
        long to = buffer.reserve(count * vertexSize);
        for (int i = 0; i < shapes.size(); i++) {
            ModelShape shape = ((ModelShape.Holder) shapes.get(i)).chimera$shape();
            shape.write(to, vertexSize, draw);
            to += (long) shape.vertices() * vertexSize;
        }
        vertices += count;
        vertexPointer = to - vertexSize;
        return true;
    }

    @Shadow
    protected abstract void ensureBuilding();

    @Shadow
    protected abstract void endLastVertex();

    @Unique
    private long chimera$base() {
        return ((ChimeraByteBufferBuilderAccessor) buffer).chimera$pointer();
    }
}
