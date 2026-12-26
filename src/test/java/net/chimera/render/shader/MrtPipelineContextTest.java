// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import net.chimera.shaderpack.MixinBytecode;
import net.chimera.shaderpack.PackBlendPlan;
import net.chimera.shaderpack.SpirvOutputWrites;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.tree.ClassNode;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What GraphicsPipelineMrtMixin reads of a pipeline and of the pass it is created in. */
final class MrtPipelineContextTest {
    private static final PackBlendPlan.Mode[] OFF = {PackBlendPlan.Mode.OFF};

    @Test
    void aPipelinesOwnBlendsStandInForThePasss() {
        PipelineSide side = new PipelineSide();
        assertNull(side.attachmentBlends(), "no pass is open");
        try {
            MrtPipelineContext.begin(new int[] {37}, 8, OFF);
            assertArrayEquals(OFF, side.attachmentBlends());
            side.contract = MrtPipelineContext.contract(new int[] {97}, null);
            assertNull(side.attachmentBlends(), "its own keep the host's");
        } finally {
            MrtPipelineContext.end();
        }
        assertNull(new PipelineSide().attachmentBlends(), "the pass has ended");
    }

    /** CameraMotion would take the depth tag of a variant that writes no depth for a surface. */
    @Test
    void aVariantWithoutDepthLeavesTheObjectMotionAlone() {
        PipelineSide side = new PipelineSide();
        assertEquals(SpirvOutputWrites.ALL, side.writtenOutputs(false), "none recorded");
        side.objectMotionAttachment = 3;
        side.writtenOutputs = 0b1011;
        assertEquals(0b1011, side.writtenOutputs(true));
        assertEquals(0b0011, side.writtenOutputs(false));
        side.depthDrawnFirst = true;
        assertEquals(0b1011, side.writtenOutputs(false), "the surface whose depth is there");
    }

    /** A pass with no attachment is refused for that, and one with too many for the limit it passes. */
    @Test
    void aPassContractNamesTheAttachmentsItWasGiven() {
        try {
            assertEquals("MRT needs 1 to 8 attachments, got 0", assertThrows(IllegalArgumentException.class,
                    () -> MrtPipelineContext.begin(new int[0], 8)).getMessage());
            assertEquals("MRT needs 1 to 4 attachments, got 5", assertThrows(IllegalArgumentException.class,
                    () -> MrtPipelineContext.begin(new int[5], 4)).getMessage());
        } finally {
            MrtPipelineContext.end();
        }
    }

    /**
     * The per-pipeline state is a field every GraphicsPipeline carries (ChimeraPipelineSideMixin), so
     * it goes with the pipeline and a draw reads it without a map lookup.
     */
    @Test
    void everyGraphicsPipelineCarriesItsSide() throws IOException {
        // MixinTargetAuditTest checks that it is registered and resolves against GraphicsPipeline
        ClassNode mixin = MixinBytecode.nativeClass("net/chimera/mixin/ChimeraPipelineSideMixin");
        assertTrue(mixin.interfaces.contains("net/chimera/render/shader/PipelineSide$Holder"));
        for (String owner : List.of("net/chimera/render/shader/MrtPipelineContext",
                "net/chimera/render/shader/IrisDrawState",
                "net/chimera/render/shader/GeometryStageModules")) {
            ClassNode node = MixinBytecode.nativeClass(owner);
            assertTrue(node.fields.stream().noneMatch(field -> field.desc.equals("Ljava/util/Map;")),
                    owner + " keeps no map keyed by the pipeline");
        }
    }
}
