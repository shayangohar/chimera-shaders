// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import com.google.common.base.Throwables;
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
import net.vulkanmod.vulkan.device.DeviceManager;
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
 * Whether a pack's terrain program draws vertices where they stand, as {@link HiddenTerrain} assumes. It is measured
 * for as long as anything is left out, since rain, the hour or a dimension may change it. Render thread only.
 */
final class PlacedCheck {
    enum Verdict {
        /** Everything draws, and is measured. */
        UNKNOWN,
        ALLOWED,
        REFUSED
    }

    /** What the frames measured so far add up to. */
    static final class Findings {
        /** How far beyond its blocks a section's box reaches: a little for swaying plants, or more. */
        private static final float[] MARGINS = {0.5F, 1};
        /** The frames in which no vertex may be out of place before anything is left out. */
        static final int CLEAN_FRAMES = 30;
        private int step;
        private int cleanFrames;
        private int age = FRESH_FRAMES;
        private String refused;

        void frame() {
            age = Math.min(age + 1, FRESH_FRAMES);
        }

        /** A frame measured at {@code at} compared so many vertices, and found {@code out} of place or in depth. */
        void found(int at, int compared, int out) {
            if (refused != null || at != step || compared == 0) return;
            if (out == 0) {
                cleanFrames++;
                age = 0;
            } else if (step + 1 < MARGINS.length) {
                step++;
                cleanFrames = 0;
                age = FRESH_FRAMES;
            } else {
                refused = "it moves vertices " + ((out & 1) != 0 ? "out of place" : "in depth");
            }
        }

        void refuse(String reason) {
            if (refused == null) refused = reason;
        }

        String refused() {
            return refused;
        }

        int step() {
            return step;
        }

        float margin() {
            return MARGINS[step];
        }

        Verdict verdict() {
            if (refused != null) return Verdict.REFUSED;
            return cleanFrames < CLEAN_FRAMES ? Verdict.UNKNOWN : Verdict.ALLOWED;
        }

        /** Whether the last frames were measured, and are those of a program that may be tested. */
        boolean fresh() {
            return verdict() == Verdict.ALLOWED && age < FRESH_FRAMES;
        }
    }

    /** What was measured longer ago than this many frames may not hold any more. */
    static final int FRESH_FRAMES = 6;
    private static final int RUNS = 8;
    /** One run in so many is the cutout layer's, where packs move most. */
    private static final int CUTOUT_EVERY = 3;
    private static final int MOST_INDICES = 256 * 6;
    private static final int COMMAND_BYTES = 5 * Integer.BYTES;
    // less than what the test's boxes allow for, by some for rounding
    private static final float ALLOWED_BLOCKS = 0.8F;
    private static final float ALLOWED_PIXELS = 0.75F * HiddenTest.SLACK_PIXELS;
    private static final float ALLOWED_DEPTH = 0.5F * HiddenTest.SLACK_DEPTH;

    private record Placed(GraphicsPipeline pipeline, UBO report) {}

    private final String program;
    /** The check's own. */
    private final LaneVariants variants;
    private final Findings findings = new Findings();
    private boolean wanted;
    private GrownBuffer[] reports = new GrownBuffer[0];
    /** Per frame slot, the step its last frame was measured at, or -1 when it was not. */
    private int[] measured = new int[0];
    private int nextRun;
    private int nextFar;

    PlacedCheck(String program, LaneVariants variants) {
        this.program = program;
        this.variants = variants;
        if (!PackDevice.current().features().contains("vertexPipelineStoresAndAtomics")) {
            findings.refuse("this device can't measure where it draws");
        }
    }

    Verdict verdict() {
        return findings.verdict();
    }

    /** Whether anything may be left out in this frame; if not yet, {@link #want} has it measured. */
    boolean fresh() {
        return findings.fresh();
    }

    float margin() {
        return findings.margin();
    }

    /** Says whether the frame would leave something out if it might. */
    void want(boolean culls) {
        wanted = culls;
    }

    /** Whether the frame has to be measured though it leaves nothing out. */
    boolean wanted() {
        return wanted || verdict() == Verdict.UNKNOWN;
    }

    private void refuse(String reason) {
        findings.refuse(reason);
        ChimeraMod.LOGGER.info("[chimera] {} draws hidden terrain too, as {}", program, findings.refused());
    }

    String report() {
        return findings.refused() == null ? "" : "; hidden parts too, as " + findings.refused();
    }

    /** Begins a frame with what the slot's last one measured, whose fence has passed. */
    void collect() {
        findings.frame();
        int slot = Renderer.getCurrentFrame();
        if (slot >= measured.length || measured[slot] < 0) return;
        Verdict before = verdict();
        long report = reports[slot].address();
        findings.found(measured[slot], MemoryUtil.memGetInt(report + PlacedTerrainStage.COMPARED_OFFSET),
                MemoryUtil.memGetInt(report + PlacedTerrainStage.FOUND_OFFSET));
        measured[slot] = -1;
        if (verdict() == before || verdict() == Verdict.UNKNOWN) return;
        ChimeraMod.LOGGER.info("[chimera] {} {}", program, verdict() == Verdict.REFUSED
                ? "draws hidden terrain too, as " + findings.refused()
                : "keeps terrain within " + ALLOWED_BLOCKS * margin() + " blocks of its place");
    }

    /**
     * Measures some of the draws in {@code lists}, in the open opaque layer with its state set, and draws nothing.
     * Returns whether it bound another program. {@code width} and {@code height} are the target's.
     */
    boolean measure(HiddenLists lists, List<ChunkArea> areas, double x, double y, double z, int width, int height) {
        Placed placed = lists.sections() == 0 || verdict() == Verdict.REFUSED ? null : placed();
        if (placed == null || !ExpectedDraws.ready(placed.pipeline)) return false;
        int slot = Renderer.getCurrentFrame();
        Renderer renderer = Renderer.getInstance();
        try {
            placed.report.setUniformBuffer(allowances(slot, width, height).buffer());
            // throws here if the driver refused the pipeline
            renderer.bindGraphicsPipeline(placed.pipeline);
            renderer.uploadAndBindUBOs(placed.pipeline);
        } catch (RuntimeException failure) {
            refuse("where it draws can't be measured: " + failure.getMessage());
            return true;
        }
        // what is about to be left out, or all while nothing is
        int opaque = lists.count(HiddenLists.REST) > 0 ? HiddenLists.REST : HiddenLists.FIRST;
        for (int i = 0; i < RUNS; i++) {
            boolean cutout = i % CUTOUT_EVERY == CUTOUT_EVERY - 1 && lists.count(HiddenLists.CUTOUT) > 0;
            int list = cutout ? HiddenLists.CUTOUT : opaque;
            int runs = lists.count(list);
            if (runs == 0) continue;
            // areas come nearest first, so the last draws are far off
            int run = i % 2 == 0 ? nextRun++ % runs : runs - 1 - nextFar++ % Math.max(1, runs / 8);
            draw(lists, list, run, areas, placed.pipeline, x, y, z);
        }
        measured[slot] = findings.step();
        return true;
    }

    private static void draw(HiddenLists lists, int list, int run, List<ChunkArea> areas, GraphicsPipeline pipeline,
                             double x, double y, double z) {
        VkCommandBuffer commands = Renderer.getCommandBuffer();
        areas.get(lists.areaOf(list, run)).getDrawBuffers().bindBuffers(commands, pipeline,
                list == HiddenLists.CUTOUT ? TerrainRenderType.CUTOUT : TerrainLayers.OPAQUE, x, y, z);
        ByteBuffer draws = lists.draws(list);
        int at = run * COMMAND_BYTES;
        vkCmdDrawIndexed(commands, Math.min(draws.getInt(at), MOST_INDICES), 1, draws.getInt(at + 8),
                draws.getInt(at + 12), draws.getInt(at + 16));
    }

    private Placed placed() {
        Stage stage = new Stage(ChimeraTerrainPipelines.getTerrainVertexFormat());
        try {
            return variants.get(stage, stage, built -> {
                List<UBO> buffers = built.pipeline().getBuffers();
                return new Placed(built.pipeline(), buffers.get(buffers.size() - 1));
            });
        } catch (RuntimeException failure) {
            // the outer one only names the build
            refuse("where it draws can't be measured: "
                    + PackFailureNotices.oneLine(Throwables.getRootCause(failure).getMessage()));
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

    /** {@code program}'s descriptors and the report's; {@code limit} is how many storage buffers a draw may bind. */
    static PackDescriptorLayout descriptors(PackDescriptorLayout program, int firstBinding, int limit) {
        List<PackDescriptorLayout.StorageBuffer> storage = new ArrayList<>(program.storageBuffers());
        // no pack buffer has a negative index
        storage.add(new PackDescriptorLayout.StorageBuffer(firstBinding, VK_SHADER_STAGE_VERTEX_BIT,
                PlacedTerrainStage.BUFFER_BYTES, -1));
        PackDescriptorLayout layout = new PackDescriptorLayout(program.uniformBlocks(), storage, program.images(),
                program.pushConstants());
        layout.checkStorageBuffers(limit, "this check");
        return layout;
    }

    void cleanUp() {
        variants.cleanUp();
        for (GrownBuffer report : reports) if (report != null) report.free();
        reports = new GrownBuffer[0];
        measured = new int[0];
        findings.refuse("the pack is unloaded");
    }

    /** @param format the terrain vertex the level is meshed in */
    private record Stage(VertexFormat format) implements PackPipelines.VertexVariant {
        @Override
        public ObjectMotionOutput.Stages stages(String boundVertex, String boundFragment, int firstBinding) {
            return PlacedTerrainStage.of(boundVertex, firstBinding);
        }

        @Override
        public PackDescriptorLayout descriptors(PackDescriptorLayout program, int firstBinding) {
            return PlacedCheck.descriptors(program, firstBinding,
                    DeviceManager.deviceProperties.limits().maxDescriptorSetStorageBuffersDynamic());
        }

        @Override
        public boolean depthOnly() {
            return true;
        }

        @Override
        public String toString() {
            return "the check of where terrain is drawn";
        }
    }
}
