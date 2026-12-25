// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.ChimeraMod;
import net.chimera.config.TerrainDepthFirst;
import net.chimera.render.DepthFirst.Turn;
import net.chimera.render.shader.ExpectedDraws;
import net.chimera.render.shader.MrtPipelineContext;
import net.chimera.render.shader.PipelineSide;
import net.chimera.shaderpack.PackPipelines;
import net.chimera.shaderpack.PackWorkers;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.shader.PipelineState;

import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.function.Consumer;

/**
 * What {@link DepthFirst} draws a pack's terrain program with, and what is known of it. Workers compile it once a layer
 * first wants it. The program then draws as always until this driver has shown that both ways give one picture, and
 * goes on being checked now and then; one pixel that differs ends its use.
 */
final class DepthFirstPipelines implements DepthFirst.Pipelines {
    private static final String GPU_PASS = "depth first";

    private final String program;
    private final PackPipelines.PackTerrain terrain;
    private final Consumer<GraphicsPipeline> attach;
    private final DepthFirstQueries queries;
    private final DepthFirstPlan plan = new DepthFirstPlan();
    private FutureTask<PackPipelines.TerrainDepth> compiling;
    private GraphicsPipeline depth;
    private boolean off;
    private List<Turn> turns = DepthFirst.TODAY;
    /** Whether this frame has created a variant. */
    private boolean created;
    private long frameEnd;

    /** {@code attach} gives a pipeline the program's images and buffers, or throws. */
    DepthFirstPipelines(String program, PackPipelines.PackTerrain terrain, DepthFirstQueries queries,
                        Consumer<GraphicsPipeline> attach) {
        this.program = program;
        this.terrain = terrain;
        this.queries = queries;
        this.attach = attach;
    }

    /** Chooses for the frame about to be drawn; {@code view} is what the times found so far hold for. */
    void beginFrame(TerrainDepthFirst mode, Object view) {
        created = false;
        turns = off ? DepthFirst.TODAY : plan.next(mode == TerrainDepthFirst.AUTO, view);
    }

    /** Draws a layer the way the frame goes. */
    void draw(Runnable layer) {
        if (off || !queries.measures(this)) {
            layer.run();
            return;
        }
        queries.beginLayer();
        boolean taken = DepthFirst.draw(this, turns, layer);
        // a program that isn't ready goes today's way
        queries.endLayer(taken && turns.contains(Turn.COLOUR), !taken || plan.counts());
    }

    @Override
    public void begin(Turn turn) {
        if (turn == Turn.DEPTH) GpuTimer.push(GPU_PASS);
        if (!turn.checks()) return;
        if (turns == DepthFirst.FIRST_CHECKED) TerrainRedraw.drawPart(plan.part(), DepthFirstPlan.PARTS);
        else queries.endTime();
        queries.beginCheck(turn);
    }

    @Override
    public void end(Turn turn) {
        if (turn == Turn.DEPTH) GpuTimer.pop(GPU_PASS);
        if (turn.checks()) queries.endCheck(TerrainRedraw.commands());
    }

    /** A check of {@code draws} commands is back, with whether a pixel differed; null when no answer came. */
    void checked(Turn turn, int draws, Boolean differed) {
        if (off) return;
        if (differed == null || differed) {
            off = true;
            ChimeraMod.LOGGER.info("[chimera] depth first off for {}: {}", program, differed == null
                    ? "a check gave no answer" : "it would lose pixels on this driver");
        } else if (plan.checked(turn, draws)) {
            ChimeraMod.LOGGER.debug("[chimera] depth first: {} gives one picture either way", program);
        }
    }

    /** A frame is over that waited {@code nanos} for the GPU. */
    void frameWaited(long nanos) {
        long now = System.nanoTime();
        if (frameEnd != 0) plan.waited(nanos, now - frameEnd);
        frameEnd = now;
    }

    /** A frame's layers took {@code ticks} of the GPU's clock. */
    void timed(boolean depthFirst, long ticks) {
        if (plan.timed(depthFirst, ticks)) {
            ChimeraMod.LOGGER.debug("[chimera] {} now draws {}", program,
                    plan.first() ? "depth first" : "in one go");
        }
    }

    @Override
    public GraphicsPipeline whole() {
        return terrain.pipeline();
    }

    @Override
    public GraphicsPipeline depth() {
        return depth;
    }

    @Override
    public boolean built() {
        if (off) return false;
        if (depth != null) return true;
        if (compiling == null) {
            compiling = new FutureTask<>(this::compile);
            PackWorkers.start(compiling);
        }
        if (!compiling.isDone()) return false;
        try {
            if (compiling.state() != Future.State.SUCCESS) throw new IllegalStateException(compiling.exceptionNow());
            PackPipelines.TerrainDepth compiled = compiling.resultNow();
            if (compiled.refusal() != null) {
                off = true;
                ChimeraMod.LOGGER.debug("[chimera] depth first off for {}: {}", program, compiled.refusal());
                return false;
            }
            depth = compiled.pipeline().get();
            attach.accept(depth);
            MrtPipelineContext.recordDepthDrawnFirst(whole());
            return true;
        } catch (RuntimeException failure) {
            fail(failure);
            return false;
        }
    }

    private PackPipelines.TerrainDepth compile() {
        long start = System.nanoTime();
        PackPipelines.TerrainDepth compiled = terrain.depth().get();
        ChimeraMod.LOGGER.debug("[chimera] depth first: compiled {} in {} ms", program,
                (System.nanoTime() - start) / 1_000_000);
        return compiled;
    }

    @Override
    public boolean ready(GraphicsPipeline pipeline) {
        if (off || !ExpectedDraws.ready(pipeline)) return false;
        PipelineState state = PipelineState.getCurrentPipelineState(Renderer.getInstance().getBoundRenderPass());
        if (((PipelineSide.Holder) (Object) pipeline).chimera$holds(state)) return true;
        // no worker makes those for VulkanMod's own passes, so they are spread over some frames
        if (created) return false;
        created = true;
        try {
            // throws here if the driver refused it, while the layer can still draw as always
            pipeline.getHandle(state);
            return true;
        } catch (RuntimeException failure) {
            fail(failure);
            return false;
        }
    }

    private void fail(RuntimeException failure) {
        off = true;
        ChimeraMod.LOGGER.warn("[chimera] depth first off for {}: {}", program, failure.toString());
        ChimeraMod.LOGGER.debug("[chimera] depth first failure for {}", program, failure);
    }

    void cleanUp() {
        off = true;
        if (depth != null) depth.cleanUp();
    }
}
