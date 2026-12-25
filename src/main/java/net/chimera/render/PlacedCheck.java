// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import com.mojang.blaze3d.vertex.VertexFormat;
import net.chimera.ChimeraMod;
import net.chimera.render.shader.ChimeraTerrainPipelines;
import net.chimera.render.shader.ExpectedDraws;
import net.chimera.shaderpack.ObjectMotionOutput;
import net.chimera.shaderpack.PackDescriptorLayout;
import net.chimera.shaderpack.PackDevice;
import net.chimera.shaderpack.PackPipelines;
import net.chimera.shaderpack.PlacedTerrainStage;
import net.vulkanmod.render.chunk.ChunkArea;
import net.vulkanmod.render.vertex.TerrainRenderType;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.shader.descriptor.UBO;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT;
import static org.lwjgl.vulkan.VK10.vkCmdDrawIndexed;

/**
 * Whether a pack's terrain program draws vertices where they stand, as {@link HiddenTerrain} finds what is hidden by
 * that. It is measured on the terrain about to be left out and the furthest, and goes on being measured for as long as
 * any is, since rain, the hour or a dimension may change it. Render thread only.
 */
final class PlacedCheck {
    enum Verdict {
        /** Everything draws, and is measured. */
        UNKNOWN,
        ALLOWED,
        REFUSED
    }

    /** The frames in which no vertex may be out of place before anything is left out. */
    private static final int CLEAN_FRAMES = 30;
    private static final int RUNS = 8;
    private static final int MOST_INDICES = 256 * 6;
    private static final int COMMAND_BYTES = 5 * Integer.BYTES;
    /** How far beyond its blocks a section's box reaches: a little for swaying plants, or more where that won't do. */
    private static final float[] MARGINS = {0.5F, 1};
    // less than what the test's boxes allow for, by some for rounding
    private static final float ALLOWED_BLOCKS = 0.8F;
    private static final float ALLOWED_PIXELS = 0.75F * HiddenTest.SLACK_PIXELS;
    private static final float ALLOWED_DEPTH = 0.5F * HiddenTest.SLACK_DEPTH;

    /** The program that measures, with the buffer it reports to. */
    private record Placed(GraphicsPipeline pipeline, UBO report) {}

    private final String program;
    private final LaneVariants variants;
    private String refused;
    private int cleanFrames;
    /** Which of {@link #MARGINS} the program is held to. */
    private int step;
    private GrownBuffer[] reports = new GrownBuffer[0];
    /** Per frame slot, the step its last frame was measured at, or -1 when it was not. */
    private int[] measured = new int[0];
    private int nextRun;
    private int nextFar;

    PlacedCheck(String program, LaneVariants variants) {
        this.program = program;
        this.variants = variants;
        if (!PackDevice.current().features().contains("vertexPipelineStoresAndAtomics")) {
            refused = "this device can't measure where it draws";
        }
    }

    Verdict verdict() {
        if (refused != null) return Verdict.REFUSED;
        return cleanFrames < CLEAN_FRAMES ? Verdict.UNKNOWN : Verdict.ALLOWED;
    }

    /** How far the program may move a vertex from its place, in blocks. */
    float margin() {
        return MARGINS[step];
    }

    private void refuse(String reason) {
        refused = reason;
        ChimeraMod.LOGGER.info("[chimera] {} draws hidden terrain too, as {}", program, reason);
    }

    /** For the GPU timer. */
    String report() {
        return refused == null ? "" : "; hidden parts too, as " + refused;
    }

    /** Reads what the slot's last frame measured, whose fence has passed. */
    void collect() {
        int slot = Renderer.getCurrentFrame();
        if (slot >= measured.length || measured[slot] < 0) return;
        boolean current = measured[slot] == step;
        measured[slot] = -1;
        if (refused != null || !current) return;
        long report = reports[slot].address();
        int out = MemoryUtil.memGetInt(report + PlacedTerrainStage.FOUND_OFFSET);
        if (out != 0 && step + 1 < MARGINS.length) {
            step++;
            cleanFrames = 0;
        } else if (out != 0) {
            refuse("it moves vertices " + ((out & 3) != 0 ? "out of place" : "in depth"));
        } else if (MemoryUtil.memGetInt(report + PlacedTerrainStage.COMPARED_OFFSET) != 0
                && ++cleanFrames == CLEAN_FRAMES) {
            ChimeraMod.LOGGER.debug("[chimera] {} draws terrain within {} blocks of its place", program,
                    ALLOWED_BLOCKS * margin());
        }
    }

    /**
     * Measures some of the draws in {@code lists}, in the open layer with its state set, and draws nothing. Returns
     * whether it bound another program. {@code width} and {@code height} are the target's.
     */
    boolean measure(HiddenLists lists, List<ChunkArea> areas, TerrainRenderType type, double x, double y, double z,
                    int width, int height) {
        // what is about to be left out, or all while nothing is
        int list = lists.count(HiddenLists.REST) > 0 ? HiddenLists.REST : HiddenLists.FIRST;
        int runs = lists.count(list);
        Placed placed = runs == 0 || refused != null ? null : placed();
        if (placed == null || !ExpectedDraws.ready(placed.pipeline)) return false;
        int slot = Renderer.getCurrentFrame();
        placed.report.setUniformBuffer(allowances(slot, width, height).buffer());
        Renderer renderer = Renderer.getInstance();
        renderer.bindGraphicsPipeline(placed.pipeline);
        renderer.uploadAndBindUBOs(placed.pipeline);
        VkCommandBuffer commands = Renderer.getCommandBuffer();
        ByteBuffer draws = lists.draws(list);
        // areas come nearest first, so the last draws are far off
        int far = Math.max(1, runs / 8);
        for (int i = 0; i < Math.min(RUNS, runs); i++) {
            int run = i % 2 == 0 ? nextRun++ % runs : runs - 1 - nextFar++ % far;
            areas.get(lists.areaOf(list, run)).getDrawBuffers().bindBuffers(commands, placed.pipeline, type, x, y, z);
            int at = run * COMMAND_BYTES;
            vkCmdDrawIndexed(commands, Math.min(draws.getInt(at), MOST_INDICES), 1, draws.getInt(at + 8),
                    draws.getInt(at + 12), draws.getInt(at + 16));
        }
        measured[slot] = step;
        return true;
    }

    private Placed placed() {
        Stage stage = new Stage(ChimeraTerrainPipelines.getTerrainVertexFormat());
        try {
            return variants.get(stage, stage, built -> {
                List<UBO> buffers = built.pipeline().getBuffers();
                return new Placed(built.pipeline(), buffers.get(buffers.size() - 1));
            });
        } catch (RuntimeException failure) {
            refuse("where it draws can't be measured: " + failure.getMessage());
            return null;
        }
    }

    private GrownBuffer allowances(int slot, int width, int height) {
        if (slot >= reports.length) {
            reports = Arrays.copyOf(reports, slot + 1);
            int known = measured.length;
            measured = Arrays.copyOf(measured, slot + 1);
            Arrays.fill(measured, known, slot + 1, -1);
        }
        if (reports[slot] == null) reports[slot] = new GrownBuffer(false);
        reports[slot].ensure(PlacedTerrainStage.BUFFER_BYTES);
        long at = reports[slot].address();
        MemoryUtil.memSet(at, 0, PlacedTerrainStage.BUFFER_BYTES);
        MemoryUtil.memPutFloat(at, ALLOWED_BLOCKS * margin());
        MemoryUtil.memPutFloat(at + 4, 2 * ALLOWED_PIXELS / width);
        MemoryUtil.memPutFloat(at + 8, 2 * ALLOWED_PIXELS / height);
        MemoryUtil.memPutFloat(at + 12, ALLOWED_DEPTH);
        return reports[slot];
    }

    /** The variants go with the pack's lanes. */
    void cleanUp() {
        for (GrownBuffer report : reports) if (report != null) report.free();
        reports = new GrownBuffer[0];
        measured = new int[0];
        if (refused == null) refused = "the pack is unloaded";
    }

    /** @param format the terrain vertex the level is meshed in */
    private record Stage(VertexFormat format) implements PackPipelines.VertexVariant {
        @Override
        public ObjectMotionOutput.Stages stages(String boundVertex, String boundFragment, int firstBinding) {
            return PlacedTerrainStage.of(boundVertex, firstBinding);
        }

        @Override
        public PackDescriptorLayout descriptors(PackDescriptorLayout program, int firstBinding) {
            List<PackDescriptorLayout.StorageBuffer> storage = new ArrayList<>(program.storageBuffers());
            // no pack buffer has a negative index
            storage.add(new PackDescriptorLayout.StorageBuffer(firstBinding, VK_SHADER_STAGE_VERTEX_BIT,
                    PlacedTerrainStage.BUFFER_BYTES, -1));
            return new PackDescriptorLayout(program.uniformBlocks(), storage, program.images(),
                    program.pushConstants());
        }

        @Override
        public boolean depthOnly() {
            return true;
        }

        /** As the log names it. */
        @Override
        public String toString() {
            return "the check of where terrain is drawn";
        }
    }
}
