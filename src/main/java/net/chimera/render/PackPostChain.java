// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.render.shader.ChimeraEntityBridge;
import net.chimera.render.shader.ChimeraSkyBridge;
import net.chimera.render.shader.ChimeraTerrainPipelines;
import net.chimera.render.shader.MrtPipelineContext;
import net.chimera.render.shader.PackGeometryContext;
import net.chimera.shaderpack.ConformanceReport;
import net.chimera.shaderpack.DlssPackOverrides;
import net.chimera.shaderpack.DlssSplitPlan;
import net.chimera.shaderpack.PackFlipPlan;
import net.chimera.shaderpack.PackFrameSchedulePlan;
import net.chimera.shaderpack.PackPipelines;
import net.chimera.shaderpack.PackProgram;
import net.chimera.shaderpack.PackProgramPlan;
import net.chimera.shaderpack.PackResourcePlan;
import net.chimera.shaderpack.PackTargetGraphPlan;
import net.chimera.shaderpack.PassComputePlan;
import net.chimera.shaderpack.PostTargetPlan;
import net.chimera.shaderpack.TargetStep;
import net.chimera.upscale.Upscaler;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.framebuffer.Framebuffer;
import net.vulkanmod.vulkan.framebuffer.RenderPass;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.lwjgl.vulkan.VK10.*;

/**
 * Runs the pack's post programs in each frame window, final before the hand. A step that cannot run becomes an
 * identity boundary, so the frame still presents.
 */
final class PackPostChain {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    /** colortex0's clear colour this frame, which the tail's targets open with too. */
    private float[] colortex0Clear;
    private final ChimeraMainPass pass;

    /** The stage whose failure the window's abort turns into the pack's fallback; null for none. */
    private String escalatedStage;

    PackPostChain(ChimeraMainPass pass) {
        this.pass = pass;
    }

    /** One post stage in the session's run order, with the targets it writes. */
    record PackPostExecution(
            String name,
            List<Integer> outputTargets,
            PackPipelines.PackPost post,
            boolean finalStage
    ) {
        PackPostExecution {
            outputTargets = outputTargets == null
                    ? List.of()
                    : outputTargets.stream().distinct().sorted().toList();
        }
    }

    /** Opens the frame's target executor, with colortex0's clear colour this frame. */
    void beginPostFrame(VkCommandBuffer commandBuffer, float[] colortex0Clear) {
        VulkanImage hdrColor = pass.targets.hdrFramebuffer.getColorAttachment();
        pass.packPostTargets.beginFrame(commandBuffer, hdrColor, colortex0Clear);
        this.colortex0Clear = colortex0Clear;
        pass.packPostFrameStarted = true;
    }

    /** Whether a frame opens with pack work: setup computes due, or a begin group to open. */
    boolean hasOpeningWork() {
        return pass.packPassComputes != null && pass.packPassComputes.setupDue()
                || windowDue(PackFrameSchedulePlan.PostWindow.BEGIN);
    }

    /** Whether the prepare group opens, before the sky (PreSkyPasses). */
    boolean hasPrepareWork() {
        return windowDue(PackFrameSchedulePlan.PostWindow.PREPARE);
    }

    boolean windowDue(PackFrameSchedulePlan.PostWindow window) {
        PackTargetGraphPlan graph = pass.packPostTargets.graph();
        return windowDue(pass.packFrameSchedule.hasWindow(window), graph == null ? null : graph.flips(), window);
    }

    /**
     * A pass group opens when it has passes or its {@code flip.<group>_pre} entries change the state, as Iris
     * applies a pre-flip even to an empty group.
     */
    static boolean windowDue(boolean hasPasses, PackFlipPlan flips, PackFrameSchedulePlan.PostWindow window) {
        return hasPasses || flips != null && flips.preFlips(window);
    }

    /** Runs any due setup computes, then the BEGIN window, after the clear and before the shadow pass, as Iris does. */
    void runOpeningWindows(VkCommandBuffer commandBuffer) {
        runOverWorldTarget(commandBuffer, true, PackFrameSchedulePlan.PostWindow.BEGIN);
    }

    /** Runs the PREPARE window over the world target, after the shadow pass and before the sky. */
    void runPrepareWindow(VkCommandBuffer commandBuffer) {
        runOverWorldTarget(commandBuffer, false, PackFrameSchedulePlan.PostWindow.PREPARE);
    }

    /**
     * Closes the world pass, runs the setup computes when due and {@code setup} allows, then
     * {@code window}, adopts colortex0 into the world target and reopens it.
     */
    private void runOverWorldTarget(VkCommandBuffer commandBuffer, boolean setup,
                                    PackFrameSchedulePlan.PostWindow window) {
        Renderer.getInstance().endRenderPass(commandBuffer);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VulkanImage hdrColor = pass.targets.hdrFramebuffer.getColorAttachment();
            hdrColor.transitionImageLayout(stack, commandBuffer, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            if (setup && pass.packPassComputes != null && pass.packPassComputes.setupDue()
                    && pass.packPostFrameStarted) {
                // Iris's setup computes, after a full clear of new targets and before the begin passes
                GpuTimer.push("setup");
                try {
                    pass.packPassComputes.dispatchSetup(commandBuffer, computeSources(commandBuffer));
                    if (pass.packAdvancedImageOwner != null) {
                        pass.packAdvancedImageOwner.afterImageWrites(commandBuffer);
                    }
                } finally {
                    GpuTimer.pop("setup");
                }
            }
            if (windowDue(window)) runPackPostWindow(commandBuffer, hdrColor, window);
            if (pass.session.packPostChainActive) {
                pass.packPostTargets.enterWorld(commandBuffer, window, hdrColor);
            }
            hdrColor.transitionImageLayout(stack, commandBuffer, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
        }
        pass.rebindMainTarget();
    }

    /** At level end, runs EARLY unless it ran before translucents, then LATE, and commits the frame's targets. */
    void runWorldPostWindows(VkCommandBuffer commandBuffer, VulkanImage hdrColor) {
        if (!pass.packEarlyPostCompleted && windowDue(PackFrameSchedulePlan.PostWindow.EARLY)) {
            runPackPostWindow(commandBuffer, hdrColor, PackFrameSchedulePlan.PostWindow.EARLY);
            pass.packEarlyPostCompleted = true;
        }
        runPackPostWindow(commandBuffer, hdrColor, PackFrameSchedulePlan.PostWindow.LATE);
        if (pass.session.packPostChainActive) pass.packPostTargets.enterFinal(commandBuffer);
        commitPostFrame();
    }

    /** Commits the frame's target state if this frame opened it. */
    void commitPostFrame() {
        if (pass.packPostFrameStarted) {
            pass.packPostTargets.commitFrame();
            pass.packPostFrameStarted = false;
        }
    }

    /** Runs one scheduled non-final post window through the pack target graph. */
    void runPackPostWindow(
            VkCommandBuffer commandBuffer,
            VulkanImage hdrColor,
            PackFrameSchedulePlan.PostWindow window
    ) {
        if (!pass.session.packPostChainActive || !pass.packPostTargets.isConfigured()) {
            return;
        }
        ChimeraMainPass.PackRenderState previousState = pass.capturePackRenderState();
        String label = timerLabel(window);
        GpuTimer.push(label);
        try {
            if (!pass.packPostFrameStarted) {
                throw new IllegalStateException("PACK_TARGET_FRAME_NOT_STARTED:post window " + window);
            }
            pass.packPostTargets.requireFrameStarted();
            pass.packPostTargets.openPostWindow(commandBuffer, window);
            ChimeraMainPass.preparePackFullscreenState();
            for (PackPostExecution stage : pass.session.packPostExecution) {
                if (!scheduledIn(stage, window)) continue;
                runStage(commandBuffer, hdrColor, stage);
                if (pass.postTail.runsAfter(stage.name())) pass.postTail.run(commandBuffer, this, this.colortex0Clear);
            }
        } catch (RuntimeException e) {
            abortPostWindow(commandBuffer, window, e);
        } finally {
            pass.restorePackRenderState(previousState);
            GpuTimer.pop(label);
        }
        if (pass.conformanceReport != null) {
            pass.conformanceReport.addDeviation("PING_PONG_TARGETS_APPLIED");
            pass.conformanceReport.addDeviation("UNWRITTEN_TARGET_PRESERVED");
        }
    }

    private void runStage(VkCommandBuffer commandBuffer, VulkanImage hdrColor, PackPostExecution stage) {
        if (stage.post() == null && computeOnly(stage.name())) {
            if (!pass.session.stageFailures.skipped(stage.name())) {
                runComputeOnlyStage(commandBuffer, hdrColor, stage);
            }
            return;
        }
        if (stageRunnable(pass.packPostTargets, stage)) {
            runPostStage(commandBuffer, pass.packPostTargets, hdrColor, stage);
        }
    }

    /** Runs one stage after the split on the tail's window-size targets. */
    void runTailStage(VkCommandBuffer commandBuffer, PackPostTargets targets, VulkanImage hdrColor,
                      PackPostExecution stage) {
        if (stageRunnable(targets, stage)) runPostStage(commandBuffer, targets, hdrColor, stage);
    }

    /** The GPU timer's name for a window, after the programs it runs. */
    private static String timerLabel(PackFrameSchedulePlan.PostWindow window) {
        return switch (window) {
            case BEGIN -> "begin passes";
            case PREPARE -> "prepare passes";
            case EARLY -> "deferred passes";
            case LATE -> "composite passes";
            case FINAL -> "final pass";
        };
    }

    /** True when the frame schedule runs this non-final stage in the window. */
    private boolean scheduledIn(PackPostExecution stage, PackFrameSchedulePlan.PostWindow window) {
        PackFrameSchedulePlan.PostStage scheduled = pass.packFrameSchedule.postStage(stage.name());
        return !stage.finalStage() && scheduled != null && scheduled.window() == window;
    }

    /** True when the stage is installed, executable and has its inputs; otherwise marks its identity boundary. */
    private boolean stageRunnable(PackPostTargets targets, PackPostExecution stage) {
        PackPipelines.PackPost post = stage.post();
        if (post == null) {
            markPostStageIdentityBoundary(stage, "not installed");
            return false;
        }
        if (pass.session.stageFailures.skipped(stage.name())) {
            markPostStageIdentityBoundary(stage, "threw earlier this session");
            return false;
        }
        TargetStep graphStep = postGraphStep(targets, stage);
        if (graphStep == null || !graphStep.executable()) {
            markPostGraphIdentityBoundary(stage, graphStep);
            return false;
        }
        if (!targets.areInputsAvailable(post.requiredColorInputs())
                || !packDepthInputsAvailable(post.frameInputs())) {
            markPostStageIdentityBoundary(stage,
                    unavailablePostInputs(post));
            return false;
        }
        return true;
    }

    /** Runs a pass with computes and no program, then Iris's barrier; nothing is drawn or flipped. */
    private void runComputeOnlyStage(VkCommandBuffer commandBuffer, VulkanImage hdrColor, PackPostExecution stage) {
        GpuTimer.push(stage.name());
        try {
            pass.packPostTargets.beginStep(commandBuffer, stage.name());
            pass.packPassComputes.dispatchBefore(stage.name(), commandBuffer, computeSources(commandBuffer),
                    hdrColor.width, hdrColor.height);
            if (pass.packAdvancedImageOwner != null) pass.packAdvancedImageOwner.afterImageWrites(commandBuffer);
        } catch (RuntimeException failure) {
            // isolated as runPostStage isolates a drawing stage, with no rendering to abort
            String reason = ChimeraMainPass.runtimeFailureReason("post-stage:" + stage.name(), failure);
            if (pass.conformanceReport != null) {
                pass.conformanceReport.markRuntime(stage.name(), ConformanceReport.RuntimeDisposition.IDENTITY_FALLBACK,
                        "POST_RUNTIME_STAGE_FAILED:" + stage.name() + ":" + reason);
            }
            isolateOrRethrow(stage.name(), failure);
        } finally {
            GpuTimer.pop(stage.name());
        }
    }

    /**
     * Isolates {@code stage}'s failure and tells it in chat, or rethrows it when the pack must fall
     * back to vanilla instead (PostStageFailures); the window's abort then tells that.
     */
    private void isolateOrRethrow(String stage, RuntimeException failure) {
        if (!pass.session.stageFailures.isolate(stage, failure)) {
            this.escalatedStage = stage;
            throw failure;
        }
        pass.logPackRuntimeFailure("post-stage:" + stage, failure);
        String pack = PackFailureNotices.currentPack();
        PackFailureNotices.record(new PackFailureNotices.Failure(pack, stage, "runtime",
                PackFailureNotices.Outcome.SKIPPED, failure.getClass().getSimpleName() + ": " + failure.getMessage(),
                "Chimera skipped " + stage + " in " + pack + ": it threw while recording.\n"
                        + ChimeraMainPass.runtimeFailureReason("post-stage:" + stage, failure),
                failure));
        PackFailureNotices.publish();
    }

    /**
     * Draws one post stage into its graph targets. A stage that throws stays identity for the session while
     * the chain goes on; a device-level failure, or one too many, turns the pack off.
     */
    private void runPostStage(VkCommandBuffer commandBuffer, PackPostTargets targets, VulkanImage hdrColor,
                              PackPostExecution stage) {
        PackPipelines.PackPost post = stage.post();
        ProgramImageBindingTransaction<ChimeraTextureBindingState.Snapshot> previous = null;
        boolean attempted = false;
        GpuTimer.push(post.name());
        try {
            // the sides the pass reads and writes, as planned; earlier steps that did not run pass through
            targets.beginStep(commandBuffer, post.name());
            // Iris runs a pass's computes first, over the images the pass then reads
            if (pass.packPassComputes != null) {
                pass.packPassComputes.dispatchBefore(post.name(), commandBuffer, computeSources(commandBuffer),
                        hdrColor.width, hdrColor.height);
            }
            targets.generateMipmaps(commandBuffer, post.name());
            if (pass.packAdvancedImageOwner != null) pass.packAdvancedImageOwner.afterImageWrites(commandBuffer);
            pass.prepareProgramImages(post.pipeline());
            previous = pass.images.bindProgramImages(post.pipeline(), targets.sourceImages(), hdrColor,
                    DrawMaterialContext.captureLive());
            attempted = true;
            targets.prepare(post, commandBuffer);
            pass.drawFullscreen(commandBuffer, post.pipeline());
            targets.finish(commandBuffer);
        } catch (RuntimeException stageFailure) {
            if (attempted) {
                targets.abortStep(commandBuffer);
            }
            markPostStageFailure(post, stageFailure);
            isolateOrRethrow(post.name(), stageFailure);
        } finally {
            if (previous != null) previous.close();
            GpuTimer.pop(post.name());
        }
    }

    /** Aborts the frame's open targets and disables the post chain after a window fails. */
    private void abortPostWindow(VkCommandBuffer commandBuffer, PackFrameSchedulePlan.PostWindow window,
            RuntimeException failure) {
        try {
            if (pass.packPostFrameStarted) {
                pass.packPostTargets.abort(commandBuffer);
                pass.packPostFrameStarted = false;
            }
        } catch (RuntimeException abortFailure) {
            pass.logPackRuntimeFailure("post-abort:" + window, abortFailure);
        }
        String reason = ChimeraMainPass.runtimeFailureReason("post-window:" + window, failure);
        String stage = this.escalatedStage != null ? this.escalatedStage : "the " + window + " post window";
        this.escalatedStage = null;
        fallBackToVanilla("POST_RUNTIME_FAILED:" + reason, stage, failure);
        pass.logPackRuntimeFailure("post-window:" + window, failure);
    }

    /** Turns the pack off for the session after post stage {@code subject} failed, and says so in chat. */
    private void fallBackToVanilla(String deviation, String subject, RuntimeException failure) {
        turnPackOff(deviation, subject, PostStageFailures.deviceLevel(failure) ? "the device failed"
                : pass.session.stageFailures.count() >= PostStageFailures.VANILLA_AT
                ? PostStageFailures.VANILLA_AT + " passes failed" : "it threw while recording a frame", failure);
    }

    /** Turns the pack off for the session because {@code subject} failed ({@code why}), and says so in chat. */
    void turnPackOff(String deviation, String subject, String why, RuntimeException failure) {
        disablePackPostChain(deviation);
        String pack = PackFailureNotices.currentPack();
        PackFailureNotices.record(new PackFailureNotices.Failure(pack, subject, "runtime",
                PackFailureNotices.Outcome.VANILLA, why + " (" + failure.getClass().getSimpleName() + ": "
                        + failure.getMessage() + ")",
                "Chimera turned " + pack + " off after " + subject + " failed: " + why + ".\n" + deviation, failure));
        PackFailureNotices.publish();
    }

    /**
     * Runs final after the world's post passes and before the host hand, upscaled by DLSS when on. Where final
     * can't run, the output shows the world image the post passes left.
     */
    public void finishPackFinalBeforeHand() {
        if (!pass.packWorldResolved || pass.packFinalApplied) {
            return;
        }
        Arrays.fill(pass.packFinalInputs, null);
        VkCommandBuffer commandBuffer = Renderer.getCommandBuffer();
        if (pass.packDepthTargets.isConfigured()) {
            pass.packDepthTargets.commitFrame();
        }
        if (!pass.session.packPostChainActive) {
            pass.resolvePackWorldToOutput(commandBuffer);
            pass.packFinalApplied = true;
            return;
        }
        if (pass.postTail.active()) {
            finishTail(commandBuffer);
            pass.packFinalApplied = true;
            return;
        }
        if (pass.pipelines.finalPost == null) {
            upscaleWorldWithoutFinal(commandBuffer);
            pass.packFinalApplied = true;
            return;
        }
        if (!finalStageRunnable()) {
            // colortex0 before final may not be the display-ready colour DLSS's LDR mode needs, so it stays stretched
            pass.resolvePackWorldToOutput(commandBuffer);
            pass.packFinalApplied = true;
            return;
        }

        String finalName = pass.pipelines.finalPost.name();
        GpuTimer.push(finalName);
        try {
            VulkanImage finalColor = renderPackFinal(commandBuffer);
            pass.showFinal(commandBuffer, pass.upscale.upscale(commandBuffer, finalColor));
            pass.packFinalApplied = true;
        } catch (RuntimeException failure) {
            markPostStageFailure(pass.pipelines.finalPost, failure);
            try {
                Renderer.getInstance().endRenderPass(commandBuffer);
                renderIdentityResolve(commandBuffer, pass.packPostTargets.activeTarget(0));
            } catch (RuntimeException fallbackFailure) {
                pass.logPackRuntimeFailure("final-identity-resolve", fallbackFailure);
            }
            pass.packFinalApplied = true;
            // as any other stage: identity from now on, or the pack off (PostStageFailures)
            try {
                isolateOrRethrow(finalName, failure);
            } catch (RuntimeException escalated) {
                this.escalatedStage = null;
                fallBackToVanilla("POST_RUNTIME_FAILED:"
                        + ChimeraMainPass.runtimeFailureReason("post-stage:" + finalName, failure), finalName, failure);
                pass.logPackRuntimeFailure("final", failure);
            }
        } finally {
            GpuTimer.pop(finalName);
        }
    }

    /** The tail's final, already at window size; as without final when the tail didn't run this frame. */
    private void finishTail(VkCommandBuffer commandBuffer) {
        try {
            VulkanImage image = pass.postTail.finish(commandBuffer, this);
            if (image == null) {
                upscaleWorldWithoutFinal(commandBuffer);
            } else {
                pass.resolveWorldToOutput(commandBuffer, image);
            }
        } catch (RuntimeException failure) {
            PackPostExecution execution = pass.session.packFinalExecution;
            String name = execution == null ? "final" : execution.name();
            if (pass.pipelines.finalPost != null) markPostStageFailure(pass.pipelines.finalPost, failure);
            try {
                Renderer.getInstance().endRenderPass(commandBuffer);
                renderIdentityResolve(commandBuffer, pass.postTail.shown());
            } catch (RuntimeException fallbackFailure) {
                pass.logPackRuntimeFailure("final-identity-resolve", fallbackFailure);
            }
            try {
                isolateOrRethrow(name, failure);
            } catch (RuntimeException escalated) {
                this.escalatedStage = null;
                fallBackToVanilla("POST_RUNTIME_FAILED:"
                        + ChimeraMainPass.runtimeFailureReason("post-stage:" + name, failure), name, failure);
                pass.logPackRuntimeFailure("final", failure);
            }
        }
    }

    /** Without final, the output shows the world image the post passes left, upscaled by DLSS when on. */
    private void upscaleWorldWithoutFinal(VkCommandBuffer commandBuffer) {
        VulkanImage world = pass.packWorldImage(pass.targets.hdrFramebuffer.getColorAttachment());
        if (pass.upscale.runs(world)) {
            pass.resolveWorldToOutput(commandBuffer, pass.upscale.upscale(commandBuffer, world));
        } else {
            pass.resolvePackWorldToOutput(commandBuffer);
        }
    }

    /** True when final's graph step is executable and its inputs are live; otherwise marks its boundary. */
    private boolean finalStageRunnable() {
        PackPostExecution finalExecution = pass.session.packFinalExecution;
        if (finalExecution != null && pass.session.stageFailures.skipped(finalExecution.name())) {
            markPostStageIdentityBoundary(finalExecution, "threw earlier this session");
            return false;
        }
        TargetStep finalGraphStep = postGraphStep(pass.session.packFinalExecution);
        boolean finalGraphExecutable = finalGraphStep != null && finalGraphStep.executable();
        boolean finalInputsAvailable = finalGraphExecutable
                && pass.packPostTargets.areInputsAvailable(pass.pipelines.finalPost.requiredColorInputs())
                && packDepthInputsAvailable(pass.pipelines.finalPost.frameInputs());
        if (finalInputsAvailable) {
            return true;
        }
        if (pass.session.packFinalExecution != null) {
            if (!finalGraphExecutable) {
                markPostGraphIdentityBoundary(pass.session.packFinalExecution, finalGraphStep);
            } else {
                markPostStageIdentityBoundary(pass.session.packFinalExecution,
                        unavailablePostInputs(pass.pipelines.finalPost));
            }
        }
        return false;
    }

    /** Draws the final program into its own image and returns that image, readable by the resolve. */
    private VulkanImage renderPackFinal(VkCommandBuffer commandBuffer) {
        return renderPackFinal(commandBuffer, pass.packPostTargets, pass.targets.packFinalFramebuffer,
                pass.targets.packFinalRenderPass);
    }

    /** Final from the tail's targets at window size; null when final can't run there. */
    VulkanImage runTailFinal(VkCommandBuffer commandBuffer, PackPostTargets targets, Framebuffer framebuffer,
                             RenderPass renderPass) {
        PackPostExecution execution = pass.session.packFinalExecution;
        if (pass.pipelines.finalPost == null || execution == null || !pass.postTail.holds(execution.name())
                || !stageRunnable(targets, execution)) {
            return null;
        }
        return renderPackFinal(commandBuffer, targets, framebuffer, renderPass);
    }

    private VulkanImage renderPackFinal(VkCommandBuffer commandBuffer, PackPostTargets targets,
                                        Framebuffer framebuffer, RenderPass renderPass) {
        pass.prepareProgramImages(pass.pipelines.finalPost.pipeline());
        // final renders in GL row order; the caller's resolve turns it into host order
        Renderer.getInstance().endRenderPass(commandBuffer);
        targets.generateMipmaps(commandBuffer, pass.pipelines.finalPost.name());
        Renderer.getInstance().beginRendering(renderPass, framebuffer);
        ChimeraMainPass.PackRenderState finalState = pass.capturePackRenderState();
        ProgramImageBindingTransaction<ChimeraTextureBindingState.Snapshot> previous = null;
        try {
            ChimeraMainPass.preparePackFullscreenState();
            for (int target = 0; target < pass.packFinalInputs.length; target++) {
                pass.packFinalInputs[target] = targets.activeTarget(target);
            }
            VulkanImage resolved = targets.activeTarget(0);
            previous = pass.images.bindProgramImages(pass.pipelines.finalPost.pipeline(), pass.packFinalInputs,
                    resolved,
                    DrawMaterialContext.captureLive());
            pass.drawFullscreen(commandBuffer, pass.pipelines.finalPost.pipeline());
        } finally {
            if (previous != null) {
                previous.close();
            }
            pass.restorePackRenderState(finalState);
        }
        Renderer.getInstance().endRenderPass(commandBuffer);
        VulkanImage finalColor = framebuffer.getColorAttachment();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            finalColor.transitionImageLayout(stack, commandBuffer,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        }
        return finalColor;
    }

    TargetStep postGraphStep(PackPostExecution stage) {
        return postGraphStep(pass.packPostTargets, stage);
    }

    private static TargetStep postGraphStep(PackPostTargets targets, PackPostExecution stage) {
        if (stage == null || targets.graph() == null) {
            return null;
        }
        return targets.graph().step(stage.name());
    }

    /** Converts a static graph rejection into a per-stage identity boundary. */
    void markPostGraphIdentityBoundary(PackPostExecution stage, TargetStep step) {
        if (pass.session.packPostBoundaryLogged.contains(stage.name())) {
            if (!stage.finalStage()) {
                targetsOf(stage.name()).invalidateOutputs(step == null
                        ? stage.outputTargets() : step.outputTargets());
            }
            return;
        }
        String detail = step == null
                ? "graph step unavailable"
                : "graph step rejected " + step.deviations();
        if (step != null && pass.conformanceReport != null) {
            String code = graphRejectionCode(stage.name(), step);
            pass.conformanceReport.addDeviation(code);
            pass.conformanceReport.markRuntime(stage.name(),
                    ConformanceReport.RuntimeDisposition.IDENTITY_FALLBACK, code);
        }
        if (step != null) {
            // an installed pass whose targets Chimera cannot lay out; Iris would have run it
            String pack = PackFailureNotices.currentPack();
            PackFailureNotices.record(new PackFailureNotices.Failure(pack, stage.name(), "target graph",
                    PackFailureNotices.Outcome.SKIPPED, graphRejectionCode(stage.name(), step),
                    "Chimera skipped " + stage.name() + " in " + pack + ": its render targets could not be laid out.\n"
                            + String.join(", ", step.deviations())));
            PackFailureNotices.publish();
        }
        markPostStageIdentityBoundary(
                stage.name(),
                step == null ? stage.outputTargets() : step.outputTargets(),
                stage.finalStage(),
                detail);
    }

    static String graphRejectionCode(String name, TargetStep step) {
        for (String deviation : step.deviations()) {
            if (deviation.startsWith("POST_TARGET_ATTACHMENT_LIMIT:")
                    || deviation.startsWith("POST_TARGET_SIZE_CONFLICT:")
                    || deviation.startsWith("POST_TARGET_FORMAT_DEVICE_UNSUPPORTED:")
                    || deviation.startsWith("POST_TARGET_FEEDBACK_UNSUPPORTED:")) {
                return deviation;
            }
        }
        return "POST_STAGE_GRAPH_REJECTED:" + name;
    }

    /** Draws {@code hdrColor} into the output through the host resolve, after final fails. */
    @SuppressWarnings("try") // the binding scope restores descriptor state on close
    void renderIdentityResolve(VkCommandBuffer commandBuffer, VulkanImage hdrColor) {
        ChimeraMainPass.PackRenderState previousState = pass.capturePackRenderState();
        ChimeraMainPass.preparePackFullscreenState();
        GraphicsPipeline resolve = pass.outputResolvePipeline();
        try (var bindings = pass.images.bindProgramImages(resolve, null, hdrColor,
                DrawMaterialContext.captureLive())) {
            Renderer.getInstance().beginRendering(pass.targets.compositeRenderPass, pass.targets.compositeFramebuffer);
            pass.drawFullscreen(commandBuffer, resolve);
            pass.currentFramebuffer = pass.targets.compositeFramebuffer;
        } finally {
            pass.restorePackRenderState(previousState);
        }
    }

    void markPostStageFailure(PackPipelines.PackPost post, RuntimeException failure) {
        String reason = ChimeraMainPass.runtimeFailureReason("post-stage:" + post.name(), failure);
        markPostStageIdentityBoundary(post, reason);
        if (pass.conformanceReport != null) {
            pass.conformanceReport.markRuntime(post.name(),
                    ConformanceReport.RuntimeDisposition.IDENTITY_FALLBACK,
                    "POST_RUNTIME_STAGE_FAILED:" + post.name() + ":" + reason);
        }
    }

    void markPostStageIdentityBoundary(PackPipelines.PackPost post, String detail) {
        PostTargetPlan plan = post.targetPlan();
        markPostStageIdentityBoundary(
                post.name(),
                plan == null ? List.of() : plan.targetSlots(),
                plan != null && plan.isFinal(),
                detail);
    }

    void markPostStageIdentityBoundary(PackPostExecution stage, String detail) {
        markPostStageIdentityBoundary(stage.name(), stage.outputTargets(), stage.finalStage(), detail);
    }

    void markPostStageIdentityBoundary(
            String name,
            List<Integer> outputTargets,
            boolean finalStage,
            String detail
    ) {
        if (!finalStage) {
            targetsOf(name).invalidateOutputs(outputTargets);
        }
        if (!pass.session.packPostBoundaryLogged.add(name)) {
            return;
        }
        String boundary = "POST_STAGE_IDENTITY_BOUNDARY:" + name;
        if (pass.conformanceReport != null) {
            pass.conformanceReport.addDeviation(boundary);
            pass.conformanceReport.markRuntime(name,
                    ConformanceReport.RuntimeDisposition.IDENTITY_FALLBACK,
                    boundary);
        }
        if (pass.shouldLogPackRuntimeFailure(detail)) {
            LOGGER.warn("[chimera] pack {}: fallback=IDENTITY (outputs={}, {})",
                    name, outputTargets, detail);
        }
    }

    /** Turns the post chain and pack geometry overrides off, keeping their objects for teardown. */
    void disablePackPostChain(String reason) {
        pass.session.packTargetResourcesReady = false;
        pass.packPostFrameStarted = false;
        pass.windows.restorePackResourceWindow();
        if (PackGeometryContext.active()) PackGeometryContext.close();
        pass.pipelines.terrainRoute = null;
        pass.pipelines.waterRoute = null;
        ChimeraTerrainPipelines.setGeometryOverride(null);
        ChimeraTerrainPipelines.setTranslucentOverride(null);
        ChimeraEntityBridge.setEnabled(false);
        ChimeraSkyBridge.setEnabled(false);
        pass.session.packPostChainActive = false;
        pass.pipelines.finalPost = null;
        pass.session.packPostChainRejected = true;
        if (pass.conformanceReport != null) {
            pass.conformanceReport.addDeviation(reason);
            for (PackPipelines.PackPost post : pass.pipelines.postStages) {
                ConformanceReport.ProgramReport current = pass.conformanceReport.program(post.name());
                if (current == null
                        || current.runtime() != ConformanceReport.RuntimeDisposition.IDENTITY_FALLBACK) {
                    pass.conformanceReport.markRuntime(post.name(),
                            ConformanceReport.RuntimeDisposition.IDENTITY_FALLBACK, reason);
                }
            }
            pass.sessions.logConformance();
        }
    }

    static VulkanImage resolvePackColorInput(
            Integer logicalTarget,
            VulkanImage[] colorInputs,
            VulkanImage fallbackColortex
    ) {
        if (logicalTarget == null) {
            return fallbackColortex;
        }
        if (logicalTarget == 0
                && (colorInputs == null || logicalTarget >= colorInputs.length
                || colorInputs[logicalTarget] == null)) {
            return fallbackColortex;
        }
        if (logicalTarget < 0 || colorInputs == null || logicalTarget >= colorInputs.length) {
            return null;
        }
        return colorInputs[logicalTarget];
    }

    /**
     * Whether this frame holds every depth snapshot and shadow image in {@code frameInputs}; depthtex0 counts
     * while it can still be captured.
     */
    boolean packDepthInputsAvailable(List<String> frameInputs) {
        if (frameInputs == null) return true;
        for (String sampler : frameInputs) {
            if (sampler != null && sampler.startsWith("depthtex")
                    && pass.packDepthTargets.image(sampler) == null
                    && !(sampler.equals("depthtex0") && pass.depth.drawnDepthCapturable())) {
                return false;
            }
        }
        for (String sampler : frameInputs) {
            int shadowColor = PackResourcePlan.shadowColorIndex(sampler);
            if (shadowColor >= 0 && (!pass.shadowPass.shadowFrameReady
                    || pass.shadowPass.shadowMap.shadowColor(shadowColor) == null)) return false;
        }
        return true;
    }

    /** The targets {@code stage} runs on: the tail's after the split, else the chain's. */
    private PackPostTargets targetsOf(String stage) {
        return pass.postTail.holds(stage) ? pass.postTail.targets : pass.packPostTargets;
    }

    String unavailablePostInputs(PackPipelines.PackPost post) {
        ArrayList<String> missing = new ArrayList<>();
        for (int target : post.requiredColorInputs()) {
            if (!targetsOf(post.name()).currentTargetAvailable(target)) missing.add("colortex" + target);
        }
        for (String sampler : post.frameInputs()) {
            if (!packDepthInputsAvailable(List.of(sampler))) missing.add(sampler);
        }
        return "unavailable inputs " + missing;
    }

    /** The targets computes and post passes store to as colorimgN, with the formats each is bound in. */
    private Map<Integer, Set<Integer>> storageTargets() {
        Map<Integer, Set<Integer>> targets = new TreeMap<>();
        if (pass.packPassComputes != null) {
            pass.packPassComputes.storageTargets().forEach((target, formats) ->
                    targets.computeIfAbsent(target, ignored -> new TreeSet<>()).addAll(formats));
        }
        pass.packPlan.advancedResources().targetImageFormats().forEach((target, formats) ->
                targets.computeIfAbsent(target, ignored -> new TreeSet<>()).addAll(formats));
        return targets;
    }

    void configurePackPostTargets(int width, int height) {
        if (pass.session.packPostChainRejected) {
            return;
        }
        try {
            if (pass.packPlan == null) {
                return;
            }
            List<PackProgramPlan> programs = pass.packPlan.activePrograms();
            PackTargetGraphPlan full = graph(programs, width, height);
            List<PackProgramPlan> head = split(programs, full);
            pass.packTargetGraph = head == programs ? full : graph(head, width, height);
            pass.packFrameSchedule = PackFrameSchedulePlan.build(head, pass.packTargetGraph, computeDepthReads());
            // the tail's depth reads are captured at render size, then scaled
            pass.packNeedsHdrDepth = full.depth().any();
            pass.packDepthTargets.configure(width, height, full.depth());
            pass.session.packTargetResourcesReady =
                    pass.packPostTargets.configure(pass.packTargetGraph, storageTargets());
            // a resize keeps the session's pipelines
            if (pass.session.packPipelinesLoaded) confirmFullWrites();
            pass.session.packPostChainActive = pass.session.packTargetResourcesReady && runsChain(pass.packTargetGraph,
                    pass.packPassComputes != null && pass.packPassComputes.runInPostChain());
            // new targets, at load or after a resize; Iris runs its setup computes again
            if (pass.packPassComputes != null) pass.packPassComputes.requestSetup();
            if (pass.session.packPostChainActive) logSchedule();
        } catch (RuntimeException e) {
            pass.packPostTargets.cleanUp();
            pass.postTail.cleanUp();
            pass.packDepthTargets.cleanUp();
            pass.session.packPostChainActive = false;
            pass.session.packTargetResourcesReady = false;
            pass.packTargetGraph = null;
            pass.packFrameSchedule = PackFrameSchedulePlan.empty();
            pass.session.packPostChainRejected = true;
            discardPackPostPipelines();
            if (pass.conformanceReport != null) {
                pass.conformanceReport.addDeviation("POST_RESOURCE_ALLOCATION_FAILED");
                pass.sessions.logConformance();
            }
            pass.logPackRuntimeFailure("post-resource-allocation", e);
            // the world programs still draw, with nothing after them
            String pack = PackFailureNotices.currentPack();
            PackFailureNotices.record(new PackFailureNotices.Failure(pack, "the post passes", "post targets",
                    PackFailureNotices.Outcome.SKIPPED, "render targets failed: "
                            + e.getClass().getSimpleName() + ": " + e.getMessage(),
                    "Chimera skipped every post pass of " + pack + ": their render targets could not be made.\n"
                            + ChimeraMainPass.runtimeFailureReason("post-resource-allocation", e), e));
            PackFailureNotices.publish();
        }
    }

    private PackTargetGraphPlan graph(List<PackProgramPlan> programs, int width, int height) {
        return graph(programs, width, height,
                pass.packPassComputes == null ? PackTargetGraphPlan.ComputeUse.NONE : pass.packPassComputes.use());
    }

    private PackTargetGraphPlan graph(List<PackProgramPlan> programs, int width, int height,
                                      PackTargetGraphPlan.ComputeUse computes) {
        return PackTargetGraphPlan.build(programs, pass.packConfig, pass.packPlan.resources(),
                new PackTargetGraphPlan.Limits(width, height, ChimeraMainPass.deviceMaxColorAttachments(),
                        ChimeraMainPass.deviceMaxImageDimension()), computes);
    }

    /**
     * The programs that run before the upscale: all of them, or, where that splits the chain after the pack's TAA pass,
     * those up to it, with the tail installed at window size.
     */
    private List<PackProgramPlan> split(List<PackProgramPlan> programs, PackTargetGraphPlan full) {
        pass.postTail.cleanUp();
        if (!splitsWanted()) return programs;
        Framebuffer window = pass.targets.compositeFramebuffer;
        DlssSplitPlan plan = DlssSplitPlan.of(pass.packSource.options().dlss().family(), programs, full,
                pass.packPlan.resources(), computePasses());
        String why = plan.splits() ? colourRefusal(plan, programs, full) : plan.refusal();
        if (why == null) {
            List<PackProgramPlan> tail = programs.stream().filter(program -> plan.tail().contains(program.name()))
                    .toList();
            try {
                PackTargetGraphPlan tailGraph = graph(tail, window.getWidth(), window.getHeight(),
                        PackTargetGraphPlan.ComputeUse.NONE);
                if (tailGraph.targets().stream().anyMatch(target -> storageTargets().containsKey(target.index()))) {
                    why = "a pass after it stores to a target";
                } else if (!pass.postTail.configure(plan, tailGraph, window.getWidth(), window.getHeight())) {
                    why = "its targets weren't made";
                }
            } catch (RuntimeException failure) {
                why = "its targets failed: " + failure.getMessage();
            }
        }
        if (why != null) {
            pass.postTail.cleanUp();
            LOGGER.debug("[chimera] {} after final: {}", Upscaler.name(), why);
            if (pass.conformanceReport != null) pass.conformanceReport.addDeviation("DLSS_AFTER_FINAL:" + why);
            return programs;
        }
        LOGGER.debug("[chimera] {} after {}: tail {}, seeds {} {}, carries {}", Upscaler.name(), plan.stage(),
                plan.tail(), plan.seeds(), plan.depthSeeds(), plan.carried());
        if (pass.conformanceReport != null) pass.conformanceReport.addDeviation("DLSS_SPLIT:" + plan.stage());
        return programs.stream().filter(program -> !plan.tail().contains(program.name())).toList();
    }

    /** Why the running upscaler can't take the colour at the split, or null. */
    private String colourRefusal(DlssSplitPlan plan, List<PackProgramPlan> programs, PackTargetGraphPlan full) {
        String colour = "colortex" + plan.colour();
        if (!Upscaler.reads(full.target(plan.colour()).format())) return Upscaler.name() + " can't read " + colour;
        String reader = Upscaler.keepsAlpha() ? null : plan.alphaReader(programs, pass.packPlan.resources());
        return reader == null ? null : reader + " reads " + colour + "'s alpha, which " + Upscaler.name() + " drops";
    }

    /** The world is upscaled, the pack's TAA was changed for that, and the player wants what follows at full size. */
    private boolean splitsWanted() {
        return pass.targets.upscale() != null && pass.targets.compositeFramebuffer != null && pass.packSource != null
                && DlssPackOverrides.enabled() && Upscaler.postAtWindowSize();
    }

    /** Whether the post chain runs: the graph has a step, or computes run in it, as Iris runs compute-only passes. */
    static boolean runsChain(PackTargetGraphPlan graph, boolean computes) {
        return !graph.steps().isEmpty() || computes;
    }

    /** Logs the frame schedule's windows and the target graph the post chain runs on. */
    private void logSchedule() {
        Map<PackFrameSchedulePlan.PostWindow, List<String>> windows = new EnumMap<>(
                PackFrameSchedulePlan.PostWindow.class);
        for (PackFrameSchedulePlan.PostWindow window : PackFrameSchedulePlan.PostWindow.values()) {
            windows.put(window, pass.packFrameSchedule.stages(window).stream()
                    .map(PackFrameSchedulePlan.PostStage::name).toList());
        }
        LOGGER.debug("[chimera] pack frame schedule: phases={}, windows={}, depth={}, deviations={}",
                pass.packFrameSchedule.phases(), windows, pass.packTargetGraph.depth().names(),
                pass.packFrameSchedule.deviations());
        LOGGER.debug("[chimera] pack target graph: targets={}, steps={}, depth={}, "
                + "maxAttachments={}, fingerprint={}",
                pass.packTargetGraph.targets().size(), pass.packTargetGraph.steps().size(),
                pass.packTargetGraph.depth().names(), pass.packTargetGraph.maxAttachments(),
                pass.packTargetGraph.fingerprint());
    }

    /** The passes the session's loaded computes run before, with the depth snapshots they read. */
    private Map<String, Set<String>> computeDepthReads() {
        return pass.packPassComputes == null ? Map.of() : pass.packPassComputes.depthReadsByPass();
    }

    /** The passes the session's loaded computes run before; one without a program runs only them. */
    private Set<String> computePasses() {
        return computeDepthReads().keySet();
    }

    /** The images a pass's computes read now, with shadow images sampled as programs sample them. */
    PackPassComputes.ImageSources computeSources(VkCommandBuffer commandBuffer) {
        return new PackPassComputes.ImageSources() {
            @Override
            public VulkanImage[] colors() {
                return pass.packPostTargets.sourceImages();
            }

            @Override
            public VulkanImage storage(int target) {
                return pass.packPostTargets.storageSource(commandBuffer, target);
            }

            @Override
            public VulkanImage depth(String name) {
                // a snapshot, or after the level the world depth, read through its registered depth-only view
                return pass.packDepthTargets.sampledImage(name);
            }

            @Override
            public VulkanImage shadow(String resource) {
                int colour = PackResourcePlan.shadowColorIndex(resource);
                return colour >= 0 ? pass.shadowPass.shadowMap.shadowColor(colour)
                        : pass.images.shadowDepthImage(resource);
            }

            @Override
            public long shadowSampler(String resource, VulkanImage image, boolean compare) {
                return pass.shadowPass.shadowSamplerFor(resource, image, compare);
            }
        };
    }

    /** Whether a pass runs only its computes; a program Chimera could not install counts as a fallback instead. */
    private boolean computeOnly(String name) {
        return computePasses().contains(name) && PassComputePlan.runsAlone(pass.packPlan, name);
    }

    /** Builds the session's post stage order, compute-only passes included. */
    void buildPackPostExecutionPlan() {
        pass.session.packPostExecution.clear();
        pass.session.packFinalExecution = null;
        if (pass.packPrograms == null) {
            return;
        }
        List<PackProgram> postPrograms = pass.packPrograms.stream()
                .filter(program -> PostTargetPlan.isPostProgramName(program.name()))
                // a pass the pack switches off is not in the chain at all, as in Iris
                .filter(program -> pass.packPlan == null || !pass.packPlan.isProgramDisabled(program.name()))
                .sorted(Comparator.comparing(PackProgram::name, PostTargetPlan.programComparator()))
                .toList();
        String previousName = null;
        for (PackProgram program : postPrograms) {
            if (program.name().equals(previousName)) {
                continue;
            }
            previousName = program.name();
            PackPipelines.PackPost installed = null;
            for (PackPipelines.PackPost candidate : pass.pipelines.postStages) {
                if (candidate.name().equals(program.name())) {
                    installed = candidate;
                    break;
                }
            }
            List<Integer> outputs = List.of();
            PackProgramPlan planned = pass.packPlan == null
                    ? null : pass.packPlan.program(program.name());
            if (planned != null && planned.targetPlan() != null) {
                outputs = planned.targetPlan().targetSlots();
            } else if (installed != null && installed.targetPlan() != null) {
                outputs = installed.targetPlan().targetSlots();
            } else if (pass.conformanceReport != null) {
                ConformanceReport.ProgramReport report = pass.conformanceReport.program(program.name());
                if (report != null) {
                    outputs = report.targets();
                }
            }
            PackPostExecution execution = new PackPostExecution(
                    program.name(), outputs, installed, program.name().equals("final"));
            pass.session.packPostExecution.add(execution);
            if (execution.finalStage()) {
                pass.session.packFinalExecution = execution;
            }
        }
        addComputeOnlyExecutions();
        confirmFullWrites();
    }

    /** Tells the target sides which draw buffers each post step overwrites in full. */
    void confirmFullWrites() {
        Map<String, PackPipelines.PackPost> installed = new HashMap<>();
        for (PackPipelines.PackPost post : pass.pipelines.postStages) installed.put(post.name(), post);
        pass.packPostTargets.confirmFullWrites(step -> {
            PackPipelines.PackPost post = installed.get(step.program());
            return fullWrites(step, post == null ? null : writtenTargets(
                    MrtPipelineContext.writtenOutputs(post.pipeline()), post.targetPlan().targetSlots()));
        });
    }

    /** Its covered stores, or every draw buffer for a step with no pipeline, which passes through. */
    static int fullWrites(PackFlipPlan.Step step, Integer written) {
        return written == null ? targetMask(step.drawBuffers()) : step.covers() & written;
    }

    /** The targets a module storing to {@code locations} writes through {@code slots}. */
    static int writtenTargets(int locations, List<Integer> slots) {
        int targets = 0;
        for (int location = 0; location < slots.size(); location++) {
            // SpirvOutputWrites.ALL sets every bit
            if ((locations >>> location & 1) != 0) {
                targets |= targetMask(List.of(slots.get(location)));
            }
        }
        return targets;
    }

    private static int targetMask(List<Integer> targets) {
        int mask = 0;
        for (int target : targets) {
            if (target >= 0 && target <= PostTargetPlan.MAX_TARGET) mask |= 1 << target;
        }
        return mask;
    }

    /** A pass with computes and no program runs them at its place (CompositeRenderer.ComputeOnlyPass). */
    private void addComputeOnlyExecutions() {
        for (String computePass : computePasses()) {
            if (pass.session.packPostExecution.stream().noneMatch(stage -> stage.name().equals(computePass))) {
                pass.session.packPostExecution.add(new PackPostExecution(computePass, List.of(), null, false));
            }
        }
        pass.session.packPostExecution.sort(Comparator.comparing(PackPostExecution::name,
                PostTargetPlan.programComparator()));
    }

    /** Discards installed post pipelines when target graph setup fails. */
    void discardPackPostPipelines() {
        for (PackPipelines.PackPost post : pass.pipelines.postStages) {
            post.pipeline().cleanUp();
            if (pass.conformanceReport != null) {
                pass.conformanceReport.markRuntime(post.name(),
                        ConformanceReport.RuntimeDisposition.IDENTITY_FALLBACK,
                        "POST_CHAIN_FAILED");
            }
        }
        pass.pipelines.postStages.clear();
        pass.session.packPostExecution.clear();
        pass.session.packPostBoundaryLogged.clear();
        pass.session.stageFailures.clear();
        pass.pipelines.finalPost = null;
        pass.session.packFinalExecution = null;
        LOGGER.warn("[chimera] pack post chain: fallback=IDENTITY (POST_CHAIN_FAILED)");
    }
}
