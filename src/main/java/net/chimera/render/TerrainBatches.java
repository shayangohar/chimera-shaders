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

/** Draws each section's visible faces as runs against VulkanMod's shared quad index buffer. */
public final class TerrainBatches {
    public interface Parameters extends TerrainFaces.Upload {
        void chimera$setFaceEnds(int[] ends);
        void chimera$draw(TerrainBatches batch, int mask);
    }

    private static final int STRIDE = 5 * Integer.BYTES;
    // seven groups make at most four runs; a full area would overflow LWJGL's default stack
    private static final int AREA_BYTES = 512 * 4 * STRIDE;
    private static final TerrainBatches BATCH = new TerrainBatches(BufferUtils.createByteBuffer(AREA_BYTES));
    private final ByteBuffer commands;

    TerrainBatches(ByteBuffer commands) {
        this.commands = commands;
    }

    /** Opaque main-pass layers whose pipeline culls back faces. */
    public static boolean enabled(TerrainRenderType type) {
        return type != TerrainRenderType.TRANSLUCENT && type != TerrainRenderType.TRIPWIRE
                && TerrainFaces.enabled() && VRenderSystem.cull
                && VRenderSystem.cullFace == VK10.VK_CULL_MODE_BACK_BIT
                && !ChimeraRenderer.shadowPassActive() && !ShadowSectionQueue.active();
    }

    /** Draws an area's sections indirectly, or directly when {@code indirect} is null. */
    public static void draw(StaticQueue<RenderSection> queue, TerrainRenderType type, IndirectBuffer indirect,
                            double x, double y, double z) {
        ByteBuffer commands = BATCH.commands.clear();
        int cameraX = (int) Math.floor(x);
        int cameraY = (int) Math.floor(y);
        int cameraZ = (int) Math.floor(z);
        for (int i = 0; i < queue.size(); i++) {
            RenderSection section = queue.get(i);
            var parameters = (Parameters) section.getDrawParameters(type);
            parameters.chimera$draw(BATCH, TerrainFaces.mask(cameraX - section.xOffset, cameraY - section.yOffset,
                    cameraZ - section.zOffset));
        }
        int count = commands.position() / STRIDE;
        if (count == 0) return;
        VkCommandBuffer commandBuffer = Renderer.getCommandBuffer();
        Renderer.recordRasterWrite();
        if (indirect != null) {
            indirect.recordCopyCmd(commands.flip());
            VK10.vkCmdDrawIndexedIndirect(commandBuffer, indirect.getId(), indirect.getOffset(), count, STRIDE);
            return;
        }
        for (int at = 0; at < count * STRIDE; at += STRIDE) {
            VK10.vkCmdDrawIndexed(commandBuffer, commands.getInt(at), 1, commands.getInt(at + 8),
                    commands.getInt(at + 12), commands.getInt(at + 16));
        }
    }

    /** One command per run of visible groups; {@code ends} are each group's exclusive end, in quads. */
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
        commands.putInt(count).putInt(1).putInt(first).putInt(vertex).putInt(base);
    }
}
