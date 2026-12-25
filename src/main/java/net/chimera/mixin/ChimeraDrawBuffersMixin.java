// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.chimera.render.ChimeraRenderer;
import net.chimera.render.GpuTimer;
import net.chimera.render.TerrainBatches;
import net.chimera.render.TerrainCpu;
import net.chimera.render.TerrainCpu.Step;
import net.chimera.render.vertex.TerrainFaces;
import net.vulkanmod.render.PipelineManager;
import net.vulkanmod.render.chunk.RenderSection;
import net.vulkanmod.render.chunk.buffer.DrawBuffers;
import net.vulkanmod.render.chunk.build.UploadBuffer;
import net.vulkanmod.render.chunk.util.StaticQueue;
import net.vulkanmod.render.vertex.TerrainRenderType;
import net.vulkanmod.render.vertex.VertexBuilder;
import net.vulkanmod.vulkan.memory.IndirectBuffer;
import net.vulkanmod.vulkan.shader.Pipeline;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.nio.ByteBuffer;

/**
 * Keeps VulkanMod's section buffers on the live terrain format: DrawBuffers reads stride and bias once at
 * class load, but Chimera changes the format per pack. TerrainBatches culls main-view sections and
 * opaque faces. Shadow draws are recorded for storage-buffer ordering.
 */
@Mixin(value = DrawBuffers.class, remap = false)
public abstract class ChimeraDrawBuffersMixin {
    @Unique private double chimera$camX;
    @Unique private double chimera$camY;
    @Unique private double chimera$camZ;
    /** When the host's own loop began, for the GPU timer. */
    @Unique private long chimera$since;

    @Inject(method = "stageUpload", at = @At(value = "INVOKE",
            target = "Lnet/vulkanmod/render/chunk/build/UploadBuffer;getVertexBuffer()Ljava/nio/ByteBuffer;"))
    private void chimera$stageFaces(RenderSection section, UploadBuffer buffer, TerrainRenderType type,
                                    boolean full, CallbackInfoReturnable<DrawBuffers.PendingUpload> cir,
                                    @Local(name = "staged") DrawBuffers.DrawParameters staged) {
        ((TerrainBatches.Parameters) staged).chimera$setFaceEnds(((TerrainFaces.Upload) buffer).chimera$faceEnds());
    }

    @Inject(method = "bindBuffers", at = @At("HEAD"))
    private void chimera$camera(VkCommandBuffer cmd, Pipeline pipeline, TerrainRenderType type,
                                double x, double y, double z, CallbackInfo ci) {
        chimera$camX = x;
        chimera$camY = y;
        chimera$camZ = z;
    }

    @Inject(method = "buildDrawBatchesIndirect", at = @At("HEAD"), cancellable = true)
    private void chimera$indirectTerrain(IndirectBuffer indirect, StaticQueue<RenderSection> queue,
                                         TerrainRenderType type, CallbackInfo ci) {
        if (TerrainBatches.tryDraw(queue, type, indirect, chimera$camX, chimera$camY, chimera$camZ)) ci.cancel();
        else chimera$since = TerrainCpu.now();
    }

    @Inject(method = "buildDrawBatchesDirect", at = @At("HEAD"), cancellable = true)
    private void chimera$directTerrain(StaticQueue<RenderSection> queue, TerrainRenderType type, CallbackInfo ci) {
        if (TerrainBatches.tryDraw(queue, type, null, chimera$camX, chimera$camY, chimera$camZ)) ci.cancel();
        else chimera$since = TerrainCpu.now();
    }

    // the host's loop draws as it goes, so its commands count as calls
    @Inject(method = "buildDrawBatchesDirect", at = @At("RETURN"))
    private void chimera$directDrawn(StaticQueue<RenderSection> queue, TerrainRenderType type, CallbackInfo ci) {
        TerrainCpu.step(Step.CALLS, chimera$since);
        TerrainCpu.drew(queue.size(), 0, 0);
    }

    @WrapOperation(method = "buildDrawBatchesIndirect", at = @At(value = "INVOKE",
            target = "Lnet/vulkanmod/vulkan/memory/IndirectBuffer;recordCopyCmd(Ljava/nio/ByteBuffer;)V"), require = 1)
    private void chimera$copyCommands(IndirectBuffer indirect, ByteBuffer commands, Operation<Void> original,
                                      @Local(argsOnly = true) StaticQueue<RenderSection> queue) {
        TerrainCpu.drew(queue.size(), 0, 0);
        long since = TerrainCpu.step(Step.COMMANDS, chimera$since);
        original.call(indirect, commands);
        chimera$since = TerrainCpu.step(Step.COPY, since);
    }

    @ModifyExpressionValue(method = {"stageUpload", "initialVertexBufferElementCount",
            "lambda$getAreaBufferOrAlloc$0"}, at = @At(value = "FIELD",
            target = "Lnet/vulkanmod/render/chunk/buffer/DrawBuffers;VERTEX_SIZE:I"), require = 4)
    private static int chimera$liveStride(int loaded) {
        return PipelineManager.TERRAIN_VERTEX_FORMAT.getVertexSize();
    }

    /** VulkanMod biases every compressed position, Chimera's formats included; BLOCK positions are plain. */
    @ModifyExpressionValue(method = "updateChunkAreaOrigin", at = @At(value = "FIELD",
            target = "Lnet/vulkanmod/render/chunk/buffer/DrawBuffers;POS_OFFSET:F"), require = 3)
    private static float chimera$livePositionBias(float loaded) {
        return PipelineManager.TERRAIN_VERTEX_FORMAT == DefaultVertexFormat.BLOCK
                ? 0.0F : -VertexBuilder.CompressedVertexBuilder.POS_OFFSET;
    }

    @WrapOperation(method = "buildDrawBatchesDirect", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/VK10;vkCmdDrawIndexed(Lorg/lwjgl/vulkan/VkCommandBuffer;IIIII)V"), require = 1)
    private void chimera$direct(VkCommandBuffer cmd, int count, int instances, int first, int vertex, int base,
                                Operation<Void> original) {
        original.call(cmd, count, instances, first, vertex, base);
        if (GpuTimer.ENABLED && count > 0 && instances > 0) GpuTimer.terrainDraws(1);
        TerrainCpu.drew(0, 1, 1);
        if (count > 0 && instances > 0 && ChimeraRenderer.getMainPass() != null)
            ChimeraRenderer.getMainPass().recordShadowDraw();
    }

    @WrapOperation(method = "buildDrawBatchesIndirect", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/VK10;vkCmdDrawIndexedIndirect(Lorg/lwjgl/vulkan/VkCommandBuffer;JJII)V"),
                    require = 1)
    private void chimera$indirect(VkCommandBuffer cmd, long buffer, long offset, int count, int stride,
                                  Operation<Void> original) {
        original.call(cmd, buffer, offset, count, stride);
        TerrainCpu.step(Step.CALLS, chimera$since);
        TerrainCpu.drew(0, count, 1);
        if (GpuTimer.ENABLED && count > 0) GpuTimer.terrainDraws(count);
        if (count > 0 && ChimeraRenderer.getMainPass() != null)
            ChimeraRenderer.getMainPass().recordShadowDraw();
    }
}
