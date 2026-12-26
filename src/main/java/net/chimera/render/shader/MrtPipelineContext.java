// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import net.chimera.shaderpack.PackBlendPlan;
import net.chimera.shaderpack.SpirvOutputWrites;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;

import java.util.Arrays;
import java.util.Objects;

/**
 * The open pass's blends, for a pipeline without its own (PipelineSide): VulkanMod creates variants lazily inside a
 * bound pass.
 */
public final class MrtPipelineContext {
    public static final int LOGICAL_LIMIT = 8;

    /** A mode per attachment; a null one, or null for them all, keeps the host blend. */
    record Contract(PackBlendPlan.Mode[] blends) {}

    private static final ThreadLocal<Contract> PASS = new ThreadLocal<>();

    private MrtPipelineContext() {}

    public static void begin(int[] formats, int deviceMaxColorAttachments) {
        begin(formats, deviceMaxColorAttachments, null);
    }

    /** {@code blends} may be null when every attachment keeps the host blend. */
    public static void begin(int[] formats, int deviceMaxColorAttachments, PackBlendPlan.Mode[] blends) {
        validate(formats, Math.min(LOGICAL_LIMIT, Math.max(0, deviceMaxColorAttachments)));
        PASS.set(contract(formats, blends));
    }

    public static void end() {
        PASS.remove();
    }

    static PackBlendPlan.Mode[] passBlends() {
        Contract pass = PASS.get();
        return pass == null ? null : pass.blends();
    }

    /** Keeps a pipeline's own blends for the variants VulkanMod creates later. */
    public static void register(GraphicsPipeline pipeline, int[] formats, PackBlendPlan.Mode[] blends) {
        if (pipeline == null) throw new IllegalArgumentException("pipeline is required");
        validate(formats, LOGICAL_LIMIT);
        PipelineSide.of(pipeline).contract = contract(formats, blends);
    }

    public static void recordWrittenOutputs(GraphicsPipeline pipeline, int locations) {
        if (pipeline != null) PipelineSide.of(pipeline).writtenOutputs = locations;
    }

    /** Keeps which of {@code pipeline}'s attachments takes DLSS's object motion, for its later variants. */
    public static void recordObjectMotion(GraphicsPipeline pipeline, int attachment) {
        PipelineSide.of(pipeline).objectMotionAttachment = attachment;
    }

    /** Says that a variant of {@code pipeline} without depth writes draws surfaces whose depth is there already. */
    public static void recordDepthDrawnFirst(GraphicsPipeline pipeline) {
        PipelineSide.of(pipeline).depthDrawnFirst = true;
    }

    /** Blends for the pipeline's variants in VulkanMod's own render passes; all-null modes register nothing. */
    public static void registerHostPassBlends(GraphicsPipeline pipeline, PackBlendPlan.Mode[] blends) {
        if (pipeline == null || blends == null || Arrays.stream(blends).allMatch(Objects::isNull)) return;
        PipelineSide.of(pipeline).hostPassBlends = blends.clone();
    }

    /** A bit per output location {@code pipeline}'s fragment stage writes; SpirvOutputWrites.ALL when unrecorded. */
    public static int writtenOutputs(GraphicsPipeline pipeline) {
        return pipeline == null ? SpirvOutputWrites.ALL : PipelineSide.of(pipeline).writtenOutputs;
    }

    static Contract contract(int[] formats, PackBlendPlan.Mode[] blends) {
        if (blends != null && blends.length != formats.length) {
            throw new IllegalArgumentException("blend modes do not match the " + formats.length + " attachments");
        }
        return new Contract(blends == null ? null : blends.clone());
    }

    private static void validate(int[] formats, int limit) {
        int count = formats == null ? 0 : formats.length;
        if (count < 1 || count > limit) {
            throw new IllegalArgumentException("MRT needs 1 to " + limit + " attachments, got " + count);
        }
    }
}
