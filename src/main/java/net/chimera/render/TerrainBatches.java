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
import java.util.Arrays;

/**
 * Terrain's draws in place of VulkanMod's, no longer than its shared index buffer. They leave out sections too far from
 * the camera and faces turned from it, or from the light in the shadow pass; translucent sections stay back to front.
 */
public final class TerrainBatches {
    public interface Parameters extends TerrainFaces.Upload {
        void chimera$setFaceEnds(int[] ends);
        void chimera$setBounds(long bounds);
        void chimera$draw(TerrainBatches batch, int mask);

        /** The {@code mask}ed faces, with {@code instance} as the draw's first instance. */
        void chimera$drawAs(TerrainBatches batch, int mask, int instance);

        boolean chimera$empty();
    }

    static final int STRIDE = 5 * Integer.BYTES;
    /** What a section's seven groups make at most. */
    private static final int RUNS = 4;
    /** VulkanMod draws opaque quads with one shared index buffer of this many, and never grows it. */
    private static final int INDEXED_QUADS = 65536 / 4;
    /** Room for a section of a million quads. */
    private static final int LONGEST = RUNS + (1 << 20) / INDEXED_QUADS;
    // a full area would overflow LWJGL's default stack
    private static final TerrainBatches BATCH = ofSections(512);
    /** For each mask, its runs of groups: the group before one, or -1, then its last. */
    private static final int[][] RUNS_OF = new int[TerrainFaces.ALL + 1][];

    static {
        for (int mask = 0; mask < RUNS_OF.length; mask++) RUNS_OF[mask] = runs(mask);
    }

    /** The face groups the shadow pass draws, the same for every section under one light. */
    private static int shadowFaces = TerrainFaces.ALL;
    private final ByteBuffer commands;

    TerrainBatches(ByteBuffer commands) {
        this.commands = commands;
    }

    public static TerrainBatches ofSections(int sections) {
        return new TerrainBatches(BufferUtils.createByteBuffer((sections * RUNS + LONGEST) * STRIDE));
    }

    /** Whether another section might not fit. */
    public boolean full() {
        return commands.remaining() < LONGEST * STRIDE;
    }

    public void submit() {
        submit(commands, null, null);
    }

    void clear() {
        commands.clear();
    }

    /** The draws so far, from the buffer's start to its position. */
    ByteBuffer commands() {
        return commands;
    }

    int count() {
        return commands.position() / STRIDE;
    }

    /** The quads of the draws from {@code first} on. */
    int quads(int first) {
        int indices = 0;
        for (int at = first * STRIDE; at < commands.position(); at += STRIDE) indices += commands.getInt(at);
        return indices / 6;
    }

    /** The same draws with twice the room. */
    TerrainBatches grown() {
        return new TerrainBatches(BufferUtils.createByteBuffer(2 * commands.capacity()).put(commands.flip()));
    }

    /** Whether a draw of {@code type}, its state set up, may leave out faces turned away. */
    public static boolean cullsFaces(TerrainRenderType type) {
        return TerrainFaces.enabled() && dropsBackFaces(type);
    }

    /** Whether the pipelines bound now would drop the faces {@code type} leaves out. */
    private static boolean dropsBackFaces(TerrainRenderType type) {
        return type != TerrainRenderType.TRANSLUCENT && type != TerrainRenderType.TRIPWIRE && VRenderSystem.cull
                && VRenderSystem.cullFace == VK10.VK_CULL_MODE_BACK_BIT;
    }

    /** Sodium's render cylinder against a section padded by one block. The camera is section-relative. */
    static boolean withinDistance(double x, double y, double z, int radius) {
        double dx = Math.max(0, Math.abs(x - 8) - 9);
        double dz = Math.max(0, Math.abs(z - 8) - 9);
        return dx * dx + dz * dz < radius * radius && Math.abs(y - 8) < radius + 9;
    }

    /** How far the terrain drawn now reaches from the camera, in a level that ends this far below and above it. */
    static ShadowCullingFrustum.Extent extent(double below, double above) {
        int radius = WorldRenderer.getInstance().getRenderDistance() * 16;
        return extent(radius, ChimeraRenderer.packDisablesFrustumCulling(), below, above);
    }

    /** To the far corners of the last sections {@link #withinDistance}, or of the {@code whole} grid. */
    static ShadowCullingFrustum.Extent extent(int radius, boolean whole, double below, double above) {
        double side = whole ? (radius + 17) * Math.sqrt(2) : radius + 18 * Math.sqrt(2);
        return new ShadowCullingFrustum.Extent(side, Math.max(0, below) + 1, Math.max(0, above) + 1);
    }

    /** Draws an area's sections, as one batch in {@code indirect} or, where that is null, one by one. */
    public static void draw(StaticQueue<RenderSection> queue, TerrainRenderType type, IndirectBuffer indirect,
                            double x, double y, double z) {
        if (HiddenTerrain.draws(queue)) return;
        if (DepthFirst.drawsAgain()) {
            TerrainRedraw.draw(queue);
            return;
        }
        boolean shadow = ChimeraRenderer.shadowPassActive() || ShadowSectionQueue.active();
        int radius = shadow || ChimeraRenderer.packDisablesFrustumCulling() ? 0
                : WorldRenderer.getInstance().getRenderDistance() * 16;
        boolean drew = draw(queue, type, indirect, shadow, radius, x, y, z);
        if (drew && shadow && ChimeraRenderer.getMainPass() != null) ChimeraRenderer.getMainPass().recordShadowDraw();
    }

    /** Without a {@code radius} no section is too far. Returns whether there was anything to draw. */
    private static boolean draw(StaticQueue<RenderSection> queue, TerrainRenderType type, IndirectBuffer indirect,
                                boolean shadow, int radius, double x, double y, double z) {
        boolean faces = shadow ? dropsBackFaces(type) : cullsFaces(type);
        ByteBuffer commands = BATCH.commands.clear();
        int cameraX = (int) Math.floor(x);
        int cameraY = (int) Math.floor(y);
        int cameraZ = (int) Math.floor(z);
        boolean reverse = type == TerrainRenderType.TRANSLUCENT;
        int size = queue.size();
        boolean drew = false;
        long since = TerrainCpu.now();
        for (int i = 0; i < size; i++) {
            RenderSection section = queue.get(reverse ? size - 1 - i : i);
            if (radius > 0 && !withinDistance(x - section.xOffset, y - section.yOffset, z - section.zOffset,
                    radius)) continue;
            var parameters = (Parameters) section.getDrawParameters(type);
            int mask = !faces ? TerrainFaces.ALL : shadow ? shadowFaces : TerrainFaces.mask(
                    cameraX - section.xOffset, cameraY - section.yOffset, cameraZ - section.zOffset);
            if (BATCH.full()) drew |= submit(commands, indirect, queue);
            parameters.chimera$draw(BATCH, mask);
        }
        TerrainCpu.step(Step.COMMANDS, since);
        TerrainCpu.drew(size, 0, 0);
        return submit(commands, indirect, queue) || drew;
    }

    /** The face groups shadow draws keep from here on: {@link TerrainFaces#ALL}, but while a pack's pass draws. */
    static void drawShadowFaces(int mask) {
        shadowFaces = mask;
    }

    /** Whether there was anything to draw. */
    private static boolean submit(ByteBuffer commands, IndirectBuffer indirect, StaticQueue<RenderSection> queue) {
        int count = commands.position() / STRIDE;
        if (count == 0) return false;
        if (GpuTimer.ENABLED) GpuTimer.terrainDraws(count);
        VkCommandBuffer commandBuffer = Renderer.getCommandBuffer();
        Renderer.recordRasterWrite();
        long since = TerrainCpu.now();
        if (indirect != null) {
            indirect.recordCopyCmd(commands.flip());
            since = TerrainCpu.step(Step.COPY, since);
            VK10.vkCmdDrawIndexedIndirect(commandBuffer, indirect.getId(), indirect.getOffset(), count, STRIDE);
            if (DepthFirst.goesOn()) TerrainRedraw.keep(queue, count, indirect.getId(), indirect.getOffset());
            TerrainCpu.step(Step.CALLS, since);
            TerrainCpu.drew(0, count, 1);
        } else {
            drawEach(commandBuffer, commands, 0, count);
            if (DepthFirst.goesOn()) TerrainRedraw.keep(queue, count, commands);
            TerrainCpu.step(Step.CALLS, since);
            TerrainCpu.drew(0, count, count);
        }
        commands.clear();
        return true;
    }

    static void drawEach(VkCommandBuffer commandBuffer, ByteBuffer commands, int start, int end) {
        for (int at = start * STRIDE; at < end * STRIDE; at += STRIDE) {
            VK10.vkCmdDrawIndexed(commandBuffer, commands.getInt(at), 1, commands.getInt(at + 8),
                    commands.getInt(at + 12), commands.getInt(at + 16));
        }
    }

    /** One command per run of visible groups; {@code ends} are each group's exclusive end, in quads. */
    public void section(int[] ends, int mask, int count, int first, int vertex, int base) {
        if (count == 0) return;
        boolean fits = count <= INDEXED_QUADS * 6;
        boolean whole = ends == null || (mask & TerrainFaces.ALL) == TerrainFaces.ALL;
        int[] runs = RUNS_OF[mask & TerrainFaces.ALL];
        if (first != -1 || whole && fits) {
            emit(count, Math.max(0, first), vertex, base);
        } else if (whole) {
            emitQuads(0, count / 6, vertex, base);
        } else if (fits) {
            emitRuns(ends, runs, vertex, base);
        } else {
            for (int i = 0; i < runs.length; i += 2) {
                emitQuads(runs[i] < 0 ? 0 : ends[runs[i]], ends[runs[i + 1]], vertex, base);
            }
        }
    }

    /** A run without quads is written too, then over: which groups are empty is a branch a processor can't foresee. */
    private void emitRuns(int[] ends, int[] runs, int vertex, int base) {
        int at = commands.position();
        for (int i = 0; i < runs.length; i += 2) {
            int start = runs[i] < 0 ? 0 : ends[runs[i]];
            int end = ends[runs[i + 1]];
            put(at, (end - start) * 6, 0, vertex + start * 4, base);
            at += start - end >> 31 & STRIDE;
        }
        commands.position(at);
    }

    private static int[] runs(int mask) {
        int[] runs = new int[2 * RUNS];
        int size = 0;
        for (int group = 0; 1 << group <= mask; group++) {
            if ((mask & 1 << group) == 0) continue;
            if (size == 0 || runs[size - 1] != group - 1) {
                runs[size] = group - 1;
                size += 2;
            }
            runs[size - 1] = group;
        }
        return Arrays.copyOf(runs, size);
    }

    /** The section's quads from {@code start} up to {@code end}, in draws the shared index buffer can cover. */
    private void emitQuads(int start, int end, int vertex, int base) {
        for (int at = start; at < end; at += INDEXED_QUADS) {
            emit(Math.min(end - at, INDEXED_QUADS) * 6, 0, vertex + at * 4, base);
        }
    }

    private void emit(int count, int first, int vertex, int base) {
        int at = commands.position();
        put(at, count, first, vertex, base);
        commands.position(at + STRIDE);
    }

    private void put(int at, int count, int first, int vertex, int base) {
        commands.putInt(at, count).putInt(at + 4, 1).putInt(at + 8, first).putInt(at + 12, vertex)
                .putInt(at + 16, base);
    }
}
