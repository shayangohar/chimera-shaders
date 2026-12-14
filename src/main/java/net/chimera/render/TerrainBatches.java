// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.render.vertex.TerrainFaces;
import net.vulkanmod.render.chunk.RenderSection;
import net.vulkanmod.render.chunk.util.StaticQueue;
import net.vulkanmod.render.vertex.TerrainRenderType;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.VRenderSystem;
import net.vulkanmod.vulkan.memory.IndirectBuffer;
import org.lwjgl.BufferUtils;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.ByteBuffer;

/** Emits contiguous runs of visible quads against VulkanMod's shared quad index buffer. */
public final class TerrainBatches {
    public interface Parameters extends TerrainFaces.Upload {
        void chimera$setFaceEnds(int[] ends);
        void chimera$draw(TerrainBatches batch, int mask);
    }

    private static final int STRIDE = 5 * Integer.BYTES;
    // seven groups can form at most four runs. A full area would exhaust the default LWJGL stack.
    private static final int AREA_BYTES = 512 * 4 * STRIDE;
    private static final TerrainBatches BATCH = new TerrainBatches(BufferUtils.createByteBuffer(AREA_BYTES));
    private final ByteBuffer commands;
    private VkCommandBuffer direct;

    TerrainBatches(ByteBuffer commands) {
        this.commands = commands;
    }

    public static boolean enabled(TerrainRenderType type) {
        return type != TerrainRenderType.TRANSLUCENT && type != TerrainRenderType.TRIPWIRE
                && TerrainFaces.enabled() && VRenderSystem.cull
                && VRenderSystem.cullFace == VK10.VK_CULL_MODE_BACK_BIT
                && !ChimeraRenderer.shadowPassActive() && !ShadowSectionQueue.active();
    }

    /** One render-thread scratch buffer, copied into the frame's indirect buffer before the next area. */
    public static void draw(StaticQueue<RenderSection> queue, TerrainRenderType type, IndirectBuffer indirect,
                            double x, double y, double z) {
        BATCH.commands.clear();
        BATCH.direct = indirect == null ? Renderer.getCommandBuffer() : null;
        int cameraX = (int) Math.floor(x);
        int cameraY = (int) Math.floor(y);
        int cameraZ = (int) Math.floor(z);
        for (int i = 0; i < queue.size(); i++) {
            RenderSection section = queue.get(i);
            var parameters = (Parameters) section.getDrawParameters(type);
            parameters.chimera$draw(BATCH, TerrainFaces.mask(cameraX - section.xOffset, cameraY - section.yOffset,
                    cameraZ - section.zOffset));
        }
        BATCH.direct = null;
        if (indirect != null && BATCH.commands.position() > 0) {
            int count = BATCH.commands.position() / STRIDE;
            indirect.recordCopyCmd(BATCH.commands.flip());
            Renderer.recordRasterWrite();
            VK10.vkCmdDrawIndexedIndirect(Renderer.getCommandBuffer(), indirect.getId(), indirect.getOffset(),
                    count, STRIDE);
        }
    }

    public void section(int[] ends, int mask, int count, int first, int vertex, int base) {
        if (count == 0) return;
        if (ends == null || first != -1) {
            emit(count, Math.max(0, first), vertex, base);
            return;
        }
        int start = 0;
        int end = 0;
        for (int i = 0; i < ends.length; i++) {
            if (ends[i] == end) continue;
            if ((mask & 1 << i) == 0) {
                if (end > start) emit((end - start) * 6, 0, vertex + start * 4, base);
                start = ends[i];
            }
            end = ends[i];
        }
        if (end > start) emit((end - start) * 6, 0, vertex + start * 4, base);
    }

    private void emit(int count, int first, int vertex, int base) {
        if (direct != null) {
            Renderer.recordRasterWrite();
            VK10.vkCmdDrawIndexed(direct, count, 1, first, vertex, base);
        } else {
            commands.putInt(count).putInt(1).putInt(first).putInt(vertex).putInt(base);
        }
    }
}
