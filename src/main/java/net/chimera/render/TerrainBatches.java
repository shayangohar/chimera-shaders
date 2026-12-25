// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.render.TerrainCpu.Step;
import net.chimera.render.vertex.TerrainFaces;
import net.vulkanmod.render.chunk.RenderSection;
import net.vulkanmod.render.chunk.WorldRenderer;
import net.vulkanmod.render.chunk.util.StaticQueue;
import net.vulkanmod.render.vertex.TerrainRenderType;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.VRenderSystem;
import net.vulkanmod.vulkan.memory.IndirectBuffer;
import org.lwjgl.BufferUtils;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.ByteBuffer;

/** The main view's terrain draws without far sections or faces turned away; translucent sections stay back to front. */
public final class TerrainBatches {
    public interface Parameters extends TerrainFaces.Upload {
        void chimera$setFaceEnds(int[] ends);
        void chimera$draw(TerrainBatches batch, int mask);

        /** The {@code mask}ed faces, with {@code instance} as the draw's first instance. */
        void chimera$drawAs(TerrainBatches batch, int mask, int instance);

        boolean chimera$empty();
    }

    private static final int STRIDE = 5 * Integer.BYTES;
    /** What a section's seven groups make at most. */
    private static final int RUNS = 4;
    // a full area would overflow LWJGL's default stack
    private static final int AREA_BYTES = 512 * RUNS * STRIDE;
    private static final TerrainBatches BATCH = new TerrainBatches(BufferUtils.createByteBuffer(AREA_BYTES));
    /** The face groups the shadow pass draws, the same for every section under one light. */
    private static int shadowFaces = TerrainFaces.ALL;
    private final ByteBuffer commands;

    TerrainBatches(ByteBuffer commands) {
        this.commands = commands;
    }

    public static TerrainBatches ofSections(int sections) {
        return new TerrainBatches(BufferUtils.createByteBuffer(sections * RUNS * STRIDE));
    }

    /** Whether another section might not fit. */
    public boolean full() {
        return commands.remaining() < RUNS * STRIDE;
    }

    public void submit() {
        submit(commands, null);
        commands.clear();
    }

    /** Whether a draw of {@code type}, its state set up, may leave out faces turned away. */
    public static boolean cullsFaces(TerrainRenderType type) {
        return type != TerrainRenderType.TRANSLUCENT && type != TerrainRenderType.TRIPWIRE
                && TerrainFaces.enabled() && VRenderSystem.cull
                && VRenderSystem.cullFace == VK10.VK_CULL_MODE_BACK_BIT;
    }

    /** Sodium's render cylinder against a section padded by one block. The camera is section-relative. */
    static boolean withinDistance(double x, double y, double z, int radius) {
        double dx = Math.max(0, Math.abs(x - 8) - 9);
        double dz = Math.max(0, Math.abs(z - 8) - 9);
        return dx * dx + dz * dz < radius * radius && Math.abs(y - 8) < radius + 9;
    }

    /** Returns false to leave the original draw to VulkanMod. */
    public static boolean tryDraw(StaticQueue<RenderSection> queue, TerrainRenderType type, IndirectBuffer indirect,
                                  double x, double y, double z) {
        boolean faces = cullsFaces(type);
        if (ChimeraRenderer.shadowPassActive() || ShadowSectionQueue.active()) {
            if (!faces || shadowFaces == TerrainFaces.ALL) return false;
            drawShadow(queue, type, indirect);
            return true;
        }
        int radius = ChimeraRenderer.packDisablesFrustumCulling() ? 0
                : WorldRenderer.getInstance().getRenderDistance() * 16;
        if (!faces && radius <= 0) return false;

        ByteBuffer commands = BATCH.commands.clear();
        int cameraX = (int) Math.floor(x);
        int cameraY = (int) Math.floor(y);
        int cameraZ = (int) Math.floor(z);
        boolean reverse = type == TerrainRenderType.TRANSLUCENT;
        int size = queue.size();
        long since = TerrainCpu.now();
        for (int i = 0; i < size; i++) {
            RenderSection section = queue.get(reverse ? size - 1 - i : i);
            if (radius > 0 && !withinDistance(x - section.xOffset, y - section.yOffset, z - section.zOffset,
                    radius)) continue;
            var parameters = (Parameters) section.getDrawParameters(type);
            int mask = faces ? TerrainFaces.mask(cameraX - section.xOffset, cameraY - section.yOffset,
                    cameraZ - section.zOffset) : -1;
            parameters.chimera$draw(BATCH, mask);
        }
        TerrainCpu.step(Step.COMMANDS, since);
        TerrainCpu.drew(size, 0, 0);
        submit(commands, indirect);
        return true;
    }

    static void drawShadowFaces(int mask) {
        shadowFaces = mask;
    }

    private static void drawShadow(StaticQueue<RenderSection> queue, TerrainRenderType type, IndirectBuffer indirect) {
        ByteBuffer commands = BATCH.commands.clear();
        int size = queue.size();
        long since = TerrainCpu.now();
        for (int i = 0; i < size; i++) {
            ((Parameters) queue.get(i).getDrawParameters(type)).chimera$draw(BATCH, shadowFaces);
        }
        TerrainCpu.step(Step.COMMANDS, since);
        TerrainCpu.drew(size, 0, 0);
        submit(commands, indirect);
    }

    private static void submit(ByteBuffer commands, IndirectBuffer indirect) {
        int count = commands.position() / STRIDE;
        if (count == 0) return;
        if (GpuTimer.ENABLED) GpuTimer.terrainDraws(count);
        VkCommandBuffer commandBuffer = Renderer.getCommandBuffer();
        Renderer.recordRasterWrite();
        long since = TerrainCpu.now();
        if (indirect != null) {
            indirect.recordCopyCmd(commands.flip());
            since = TerrainCpu.step(Step.COPY, since);
            VK10.vkCmdDrawIndexedIndirect(commandBuffer, indirect.getId(), indirect.getOffset(), count, STRIDE);
            TerrainCpu.step(Step.CALLS, since);
            TerrainCpu.drew(0, count, 1);
            return;
        }
        for (int at = 0; at < count * STRIDE; at += STRIDE) {
            VK10.vkCmdDrawIndexed(commandBuffer, commands.getInt(at), 1, commands.getInt(at + 8),
                    commands.getInt(at + 12), commands.getInt(at + 16));
        }
        TerrainCpu.step(Step.CALLS, since);
        TerrainCpu.drew(0, count, count);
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
