// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.render.TerrainCpu.Step;
import net.vulkanmod.render.chunk.RenderSection;
import net.vulkanmod.render.chunk.util.StaticQueue;
import net.vulkanmod.vulkan.Renderer;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/** What the first of a layer's turns drew ({@link DepthFirst}), for the others to draw again. Render thread only. */
final class TerrainRedraw {
    /**
     * An area's {@code count} commands, the {@code first} of them after those kept before: in the frame's indirect
     * buffer, or in {@code direct} where that isn't null.
     */
    private record Drawn(StaticQueue<RenderSection> queue, int first, int count, long buffer, long offset,
                         ByteBuffer direct) {
        int start() {
            return Math.max(0, from - first);
        }

        int end() {
            return Math.min(count, to - first);
        }
    }

    private static final List<Drawn> DRAWN = new ArrayList<>();
    private static int kept;
    /** The commands the turn draws. */
    private static int from;
    private static int to = Integer.MAX_VALUE;

    private TerrainRedraw() {}

    static void keep(StaticQueue<RenderSection> queue, int count, long buffer, long offset) {
        add(new Drawn(queue, kept, count, buffer, offset, null));
    }

    /** Copies the {@code count} commands. */
    static void keep(StaticQueue<RenderSection> queue, int count, ByteBuffer commands) {
        ByteBuffer copy = ByteBuffer.allocate(count * TerrainBatches.STRIDE).order(commands.order());
        add(new Drawn(queue, kept, count, 0, 0, copy.put(commands.slice(0, copy.capacity()))));
    }

    private static void add(Drawn drawn) {
        DRAWN.add(drawn);
        kept += drawn.count;
    }

    static void forget() {
        DRAWN.clear();
        kept = 0;
        from = 0;
        to = Integer.MAX_VALUE;
    }

    /** From here on the layer's turns draw one of {@code parts} of the commands. */
    static void drawPart(int part, int parts) {
        from = (int) ((long) kept * part / parts);
        to = (int) ((long) kept * (part + 1) / parts);
    }

    /** How many commands a turn draws. */
    static int commands() {
        return Math.min(kept, to) - from;
    }

    /** Draws the area's commands that are the turn's. */
    static void draw(StaticQueue<RenderSection> queue) {
        for (Drawn drawn : DRAWN) {
            if (drawn.queue == queue && drawn.start() < drawn.end()) draw(drawn, drawn.start(), drawn.end());
        }
    }

    /** For each area kept, the first of its commands that is the turn's, and the end of them. */
    static List<int[]> ranges() {
        return DRAWN.stream().map(drawn -> new int[] {drawn.start(), drawn.end()}).toList();
    }

    private static void draw(Drawn drawn, int start, int end) {
        if (GpuTimer.ENABLED) GpuTimer.terrainDraws(end - start);
        VkCommandBuffer commandBuffer = Renderer.getCommandBuffer();
        Renderer.recordRasterWrite();
        long since = TerrainCpu.now();
        if (drawn.direct == null) {
            VK10.vkCmdDrawIndexedIndirect(commandBuffer, drawn.buffer,
                    drawn.offset + (long) start * TerrainBatches.STRIDE, end - start, TerrainBatches.STRIDE);
        } else {
            TerrainBatches.drawEach(commandBuffer, drawn.direct, start, end);
        }
        TerrainCpu.step(Step.CALLS, since);
    }
}
