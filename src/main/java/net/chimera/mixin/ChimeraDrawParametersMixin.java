// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.render.TerrainBatches;
import net.chimera.render.vertex.TerrainBounds;
import net.vulkanmod.render.chunk.buffer.DrawBuffers;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Face offsets ride the staged parameters and go live when the section commits. */
@Mixin(value = DrawBuffers.DrawParameters.class, remap = false)
public abstract class ChimeraDrawParametersMixin implements TerrainBatches.Parameters {
    @Shadow int indexCount;
    @Shadow int firstIndex;
    @Shadow int vertexOffset;
    @Shadow int baseInstance;
    @Unique private int[] chimera$faceEnds;
    @Unique private long chimera$bounds;

    @Override
    public int[] chimera$faceEnds() {
        return chimera$faceEnds;
    }

    @Override
    public void chimera$setFaceEnds(int[] ends) {
        chimera$faceEnds = ends;
    }

    @Override
    public long chimera$bounds() {
        return chimera$bounds;
    }

    @Override
    public void chimera$setBounds(long bounds) {
        chimera$bounds = bounds;
    }

    @Inject(method = "copyFrom", at = @At("RETURN"))
    private void chimera$copyFaces(DrawBuffers.DrawParameters source, CallbackInfo ci) {
        chimera$faceEnds = ((TerrainBatches.Parameters) source).chimera$faceEnds();
        chimera$bounds = ((TerrainBatches.Parameters) source).chimera$bounds();
    }

    @Inject(method = "clearValues", at = @At("RETURN"))
    private void chimera$clearFaces(CallbackInfo ci) {
        chimera$faceEnds = null;
        chimera$bounds = TerrainBounds.NONE;
    }

    @Override
    public void chimera$draw(TerrainBatches batch, int mask) {
        batch.section(chimera$faceEnds, mask, indexCount, firstIndex, vertexOffset, baseInstance);
    }

    @Override
    public void chimera$drawAs(TerrainBatches batch, int mask, int instance) {
        batch.section(chimera$faceEnds, mask, indexCount, firstIndex, vertexOffset, instance);
    }

    @Override
    public boolean chimera$empty() {
        return indexCount == 0;
    }
}
