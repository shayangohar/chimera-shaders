// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.ChimeraMod;
import net.chimera.shaderpack.ConformanceReport;
import net.chimera.shaderpack.GeometryOutputPlan;
import net.chimera.shaderpack.LodPipelines;
import net.chimera.shaderpack.LodPlan;
import net.chimera.shaderpack.LodProgram;
import net.chimera.shaderpack.PackPipelines.RoutedPipeline;
import net.chimera.shaderpack.PackPlan;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.vulkan.VK10.VK_FORMAT_D32_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_SAMPLED_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_TRANSFER_DST_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_TRANSFER_SRC_BIT;

/**
 * Where a pack's dh_* programs draw Distant Horizons' LODs: in windows on the pack's targets, against a depth image of
 * the LODs' own, which the pack samples as dhDepthTex the rest of the time. Opaque LODs come after the sky, and water
 * after the deferred passes, right before the game's, as in Iris. Render thread only, safe to load without Distant
 * Horizons, whose package draws the records.
 */
public final class PackLods {
    /** Who draws the LODs. */
    public enum Showing {
        /** No pack draws the world, or the one that did failed. */
        PLAIN,
        PACK,
        /** The pack has no programs for them, or one that does not run. */
        NONE
    }

    /** Records draws with a program's pipeline, inside its window. */
    @FunctionalInterface
    public interface Draws {
        void record(GraphicsPipeline pipeline);
    }

    private record Part(RoutedPipeline program, Draws draws) {
        GeometryOutputPlan outputs() {
            return program.outputPlan() != null ? program.outputPlan() : GeometryOutputPlan.empty("lods");
        }
    }

    private static Runnable water;

    private final ChimeraMainPass pass;
    /** The last loaded pack's; null before the first. */
    private LodPlan plan;
    private boolean failed;
    /** Whether anything reads {@link #opaque}. */
    private boolean keepsOpaque;
    /** Every LOD drawn so far. */
    private VulkanImage depth;
    /** The same as water starts, where the pack reads both. */
    private VulkanImage opaque;
    /** Whether {@link #depth} is this frame's. */
    private boolean drawn;

    PackLods(ChimeraMainPass pass) {
        this.pass = pass;
    }

    /** {@code draw} runs before the game's water, once the deferred passes are done. */
    public static void onWater(Runnable draw) {
        water = draw;
    }

    public static void beforeWater() {
        if (water != null) water.run();
    }

    public static Showing showing() {
        ChimeraMainPass pass = ChimeraRenderer.getMainPass();
        if (pass == null || !pass.packLoaded() || ChimeraRenderer.packFailed()) return Showing.PLAIN;
        return pass.lods().draws() ? Showing.PACK : Showing.NONE;
    }

    /** Lets go of what a pack that no longer draws LODs has. */
    public static void release() {
        ChimeraMainPass pass = ChimeraRenderer.getMainPass();
        if (pass != null) pass.lods().cleanUp();
    }

    /** Takes the plan of a pack whose programs are about to install. */
    void load(PackPlan pack) {
        plan = pack.lods();
        failed = false;
        keepsOpaque = plan.drawn() && (LodPlan.readsOpaqueDepth(pack)
                || pass.packPassComputes != null && pass.packPassComputes.readsOpaqueLodDepth());
    }

    /** What the last loaded pack draws of them; null before the first. */
    public LodPlan plan() {
        return plan;
    }

    /** The frame's LOD depth, near 0 and far 1 by dhProjection, sampled; null when none are drawn. */
    VulkanImage drawnDepth() {
        return drawn ? depth : null;
    }

    private boolean draws() {
        return plan != null && plan.drawn() && !failed && pass.pipelines.lods.containsKey(LodProgram.TERRAIN)
                && pass.pipelines.lods.containsKey(LodProgram.WATER);
    }

    /** Before Distant Horizons is asked for the frame's LODs, which it may not have yet. */
    public void beginFrame() {
        drawn = false;
    }

    /** After it was asked: a frame without opaque LODs has none of the last one's depth either. */
    public void settle() {
        if (!drawn) PackLodInputs.setDepths(null, null);
    }

    /** Draws a frame's opaque LODs and its boxes, either of which may be null. */
    public void drawOpaque(Draws solids, Draws boxes) {
        List<Part> parts = new ArrayList<>(2);
        add(parts, LodProgram.TERRAIN, solids);
        if (plan.generic()) add(parts, LodProgram.GENERIC, boxes);
        if (parts.isEmpty()) return;
        fit();
        // nothing may sample what is drawn into
        PackLodInputs.setDepths(null, null);
        if (parts.size() == 2 && sameTargets(parts.get(0), parts.get(1))) {
            draw(parts);
        } else {
            parts.forEach(part -> draw(List.of(part)));
        }
        serve(depth);
    }

    /** Draws a frame's water, blended over what the deferred passes left. */
    public void drawWater(Draws draws) {
        List<Part> parts = new ArrayList<>(1);
        add(parts, LodProgram.WATER, draws);
        if (parts.isEmpty() || !pass.translucentInputsReady(parts.get(0).program().pipeline())) return;
        fit();
        VulkanImage withoutWater = drawn && keepsOpaque ? copyOpaque() : null;
        PackLodInputs.setDepths(null, withoutWater);
        draw(parts);
        // nothing drawn before the water reads as the far plane
        serve(keepsOpaque ? withoutWater : depth);
    }

    /** Hands the pack the frame's depth, if there is any, and {@code withoutWater}, which may be null. */
    private void serve(VulkanImage withoutWater) {
        if (!drawn) return;
        // a window leaves it so; one that did not open left it as it was
        if (depth.getCurrentLayout() != VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL) {
            Renderer.getInstance().endRenderPass();
            try (MemoryStack stack = MemoryStack.stackPush()) {
                new ImageLayoutBatch(stack, 1).add(depth, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                        .record(Renderer.getCommandBuffer());
            }
        }
        PackLodInputs.setDepths(depth, withoutWater);
    }

    private void add(List<Part> parts, LodProgram program, Draws draws) {
        RoutedPipeline built = draws == null ? null : built(program);
        if (built != null) parts.add(new Part(built, draws));
    }

    /** The program; null while it compiles, and once it did not build. */
    private RoutedPipeline built(LodProgram program) {
        LaneVariants variants = pass.pipelines.lods.get(program);
        if (variants == null) return null;
        try {
            return variants.get(program, null, built -> built);
        } catch (RuntimeException unbuilt) {
            pass.pipelines.lods.remove(program).cleanUp();
            LodPipelines.recordUnbuilt(program.programName(), unbuilt);
            if (pass.conformanceReport != null) {
                pass.conformanceReport.markRuntime(program.programName(),
                        ConformanceReport.RuntimeDisposition.IDENTITY_FALLBACK, "LOD_PIPELINE_BUILD_FAILED");
                pass.sessions.logConformance();
            }
            PackFailureNotices.publish();
            return null;
        }
    }

    /** Whether one window serves both, as neither reads a target it writes. */
    private static boolean sameTargets(Part first, Part second) {
        return first.outputs().snapshotTargets().isEmpty() && second.outputs().snapshotTargets().isEmpty()
                && first.outputs().targetSlots().equals(second.outputs().targetSlots());
    }

    private void draw(List<Part> parts) {
        boolean opened = pass.windows.drawAgainst(depth, !drawn,
                () -> parts.forEach(part -> pass.images.prepareProgramImages(part.program().pipeline())),
                parts.get(0).outputs(), () -> {
                    pass.rebindMainTarget();
                    parts.forEach(part -> part.draws().record(part.program().pipeline()));
                });
        drawn |= opened;
    }

    private VulkanImage copyOpaque() {
        if (opaque == null) {
            opaque = image(VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT);
        }
        VkCommandBuffer commands = Renderer.getCommandBuffer();
        Renderer.getInstance().endRenderPass();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ChimeraShadowMap.copyDepth(stack, commands, depth, opaque);
        }
        return opaque;
    }

    /** Makes the image anew when the world's has another size. */
    private void fit() {
        VulkanImage world = pass.targets.hdrFramebuffer.getColorAttachment();
        if (depth != null && depth.width == world.width && depth.height == world.height) return;
        cleanUp();
        depth = image(VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT
                | VK_IMAGE_USAGE_TRANSFER_SRC_BIT);
    }

    private VulkanImage image(int usage) {
        VulkanImage world = pass.targets.hdrFramebuffer.getColorAttachment();
        return VulkanImage.createDepthImage(VK_FORMAT_D32_SFLOAT, world.width, world.height, usage, false, true);
    }

    /** The pack goes on without LODs until it loads again. */
    public void fail(Throwable failure) {
        if (failed) return;
        failed = true;
        cleanUp();
        String pack = PackFailureNotices.currentPack();
        ChimeraMod.LOGGER.warn("[chimera] {} goes on without Distant Horizons' terrain, after an error", pack, failure);
        PackFailureNotices.record(new PackFailureNotices.Failure(pack, "Distant Horizons' terrain", "runtime",
                PackFailureNotices.Outcome.SKIPPED, failure.getClass().getSimpleName() + ": " + failure.getMessage(),
                "Chimera stopped drawing Distant Horizons' terrain in " + pack + ": it threw while recording.\n"
                        + failure, failure));
        PackFailureNotices.publish();
    }

    /** Lets go of the images, which nothing samples from then on. */
    void cleanUp() {
        drawn = false;
        PackLodInputs.setDepths(null, null);
        if (depth != null) depth.free();
        if (opaque != null) opaque.free();
        depth = null;
        opaque = null;
    }
}
