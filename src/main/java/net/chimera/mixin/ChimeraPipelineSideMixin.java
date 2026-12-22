// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import it.unimi.dsi.fastutil.objects.Object2LongMap;
import net.chimera.render.shader.PipelineSide;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.shader.PipelineState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/** Gives every GraphicsPipeline a PipelineSide for Chimera's state, which lives and goes with the pipeline. */
@Mixin(value = GraphicsPipeline.class, remap = false)
public abstract class ChimeraPipelineSideMixin implements PipelineSide.Holder {
    @Unique
    private final PipelineSide chimera$side = new PipelineSide();

    @Shadow
    @Final
    private Object2LongMap<PipelineState> graphicsPipelines;

    @Shadow
    private long createGraphicsPipeline(PipelineState state) {
        throw new AssertionError();
    }

    @Override
    public PipelineSide chimera$side() {
        return this.chimera$side;
    }

    @Override
    public boolean chimera$holds(PipelineState state) {
        return this.graphicsPipelines.containsKey(state);
    }

    @Override
    public long chimera$create(PipelineState state) {
        return createGraphicsPipeline(state);
    }
}
