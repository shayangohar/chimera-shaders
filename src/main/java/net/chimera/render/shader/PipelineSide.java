// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import net.chimera.shaderpack.PackBlendPlan;
import net.chimera.shaderpack.SpirvOutputWrites;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.shader.Pipeline;
import net.vulkanmod.vulkan.shader.PipelineState;

/**
 * What Chimera keeps on one VulkanMod GraphicsPipeline (ChimeraPipelineSideMixin). A pack load writes it on the
 * render thread, before any thread creates the pipeline's later variants.
 */
public final class PipelineSide {
    /** A GraphicsPipeline, through ChimeraPipelineSideMixin. */
    public interface Holder {
        PipelineSide chimera$side();

        /** Whether the pipeline has its variant for {@code state}. */
        boolean chimera$holds(PipelineState state);

        /** Creates a variant the pipeline does not keep, on any thread. */
        long chimera$create(PipelineState state);
    }

    /** Null for the pass's. */
    MrtPipelineContext.Contract contract;
    /** A bit per output location the fragment stage writes. */
    int writtenOutputs = SpirvOutputWrites.ALL;
    /** The attachment DLSS's object motion goes to, or -1 (ObjectMotionOutput). */
    int objectMotionAttachment = -1;
    /** Whether a variant without depth writes draws surfaces that another pipeline wrote the depth of. */
    boolean depthDrawnFirst;
    /** Per attachment of a VulkanMod render pass, or null to keep the host's. */
    PackBlendPlan.Mode[] hostPassBlends;
    /** The blend the pipeline's draws report in place of the host's, or null. */
    PackBlendPlan.Mode programBlend;
    /** 0 without a geometry stage; the pipeline's cleanUp destroys it. */
    long geometryModule;

    static PipelineSide of(GraphicsPipeline pipeline) {
        return ((Holder) (Object) pipeline).chimera$side();
    }

    /** Per attachment of a window, the pipeline's own or else the open pass's; null to keep the host's. */
    public PackBlendPlan.Mode[] attachmentBlends() {
        return contract != null ? contract.blends() : MrtPipelineContext.passBlends();
    }

    public PackBlendPlan.Mode[] hostPassBlends() {
        return hostPassBlends;
    }

    /**
     * A bit per output location a variant writes. One that writes no depth leaves the object motion attachment
     * alone: its depth tag would name a surface it isn't (CameraMotion), unless its depth was drawn first.
     */
    public int writtenOutputs(boolean depthWrites) {
        return depthWrites || depthDrawnFirst || objectMotionAttachment < 0 ? writtenOutputs
                : writtenOutputs & ~(1 << objectMotionAttachment);
    }

    /** Null when the pipeline is not a GraphicsPipeline. */
    static PipelineSide ofBound(Pipeline pipeline) {
        return pipeline instanceof Holder holder ? holder.chimera$side() : null;
    }
}
