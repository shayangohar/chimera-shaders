// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.render.shader.ChimeraEntityBridge;
import net.chimera.render.shader.FamilyRenderType;
import net.chimera.render.shader.PackGeometryContext;
import net.chimera.shaderpack.GeometryOutputPlan;
import net.chimera.shaderpack.PackPipelines;
import net.minecraft.client.renderer.RenderType;
import net.vulkanmod.render.vertex.TerrainRenderType;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.texture.VTextureSelector;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.lwjgl.system.MemoryStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

import static org.lwjgl.vulkan.VK10.*;

/**
 * Opens and closes the windows pack geometry draws in: a family window retargets the pass to the family's
 * outputs, and a resource window binds a program's images.
 */
final class PackFamilyWindows {
    private final ChimeraMainPass pass;

    PackFamilyWindows(ChimeraMainPass pass) {
        this.pass = pass;
    }

    /**
     * Draws held batches in order, one window per run with the same outputs and stored targets. A run holds its
     * stored targets in the general layout, where a program sampling them could not bind them, so the two never
     * share a run. A run whose window cannot open is discarded, as its widened meshes have no host fallback.
     */
    void drawFamilyBatches(List<RenderType> batches, Consumer<RenderType> draw, Consumer<RenderType> discard) {
        try {
            List<RunKey> keys = new ArrayList<>(batches.size());
            for (RenderType batch : batches) keys.add(runKey(batch));
            for (int[] run : runs(keys)) {
                drawRun(batches.subList(run[0], run[1]), keys.get(run[0]).outputs(), draw, discard);
            }
        } finally {
            pass.depth.markWorldDrawn();
        }
    }

    /** What one run's batches share: the outputs their window binds and the targets they store to. */
    record RunKey(GeometryOutputPlan outputs, List<Integer> stored) {}

    /** A held batch's run key; no outputs and nothing stored for a host type's. */
    private RunKey runKey(RenderType batch) {
        if (!(batch instanceof FamilyRenderType family)) return new RunKey(null, List.of());
        return new RunKey(pass.laneWindowOutputs(family.family()),
                pass.worldStorageTargets(ChimeraEntityBridge.lanePipeline(family.family(), family.format())));
    }

    /** The runs of consecutive equal {@code keys}, in order, each as its start and end index. */
    static List<int[]> runs(List<?> keys) {
        List<int[]> runs = new ArrayList<>();
        int start = 0;
        while (start < keys.size()) {
            int end = start + 1;
            while (end < keys.size() && Objects.equals(keys.get(end), keys.get(start))) end++;
            runs.add(new int[] {start, end});
            start = end;
        }
        return runs;
    }

    /** Draws one run inside its window, or discards it when the window cannot open. */
    private void drawRun(List<RenderType> run, GeometryOutputPlan outputs, Consumer<RenderType> draw,
                         Consumer<RenderType> discard) {
        boolean drawn = drawInWindow(() -> {
            for (RenderType batch : run) {
                if (batch instanceof FamilyRenderType family) {
                    pass.prepareProgramImages(ChimeraEntityBridge.lanePipeline(family.family(), family.format()));
                }
            }
        }, outputs, () -> {
            // rendering reopens inside the window before the first batch draws
            if (outputs != null) pass.rebindMainTarget();
            run.forEach(draw);
        });
        if (!drawn) run.forEach(discard);
    }

    /**
     * Prepares the programs' images, then runs {@code draw} inside the window for {@code outputs}, or in the host
     * pass when null. False, with nothing drawn, when the window cannot open. Stored targets return to the sampled
     * layout once it ends, drawn or not.
     */
    boolean drawInWindow(Runnable prepare, GeometryOutputPlan outputs, Runnable draw) {
        try {
            prepare.run();
            if (outputs != null && !beginPackFamilyWindow(outputs)) return false;
            try {
                draw.run();
            } finally {
                if (outputs != null) endPackFamilyWindow(outputs);
            }
            return true;
        } finally {
            pass.images.releaseWorldStorage();
        }
    }

    /**
     * Runs {@code draw} as {@link #drawInWindow} does, but against {@code depth}, cleared to the far plane first where
     * {@code clear} says so, and never in the host's pass. The depth is left as an image to sample.
     */
    boolean drawAgainst(VulkanImage depth, boolean clear, Runnable prepare, GeometryOutputPlan outputs,
                        Runnable draw) {
        boolean family = outputs.requiresDynamicAttachments();
        try {
            prepare.run();
            if (family ? !beginPackFamilyWindow(outputs) : !beginWorldWindow()) return false;
            try {
                // what was copied for the draw to read
                PackVulkanBarriers.afterStorageBufferTransfer(Renderer.getCommandBuffer());
                PackGeometryContext.useDepth(depth, clear);
                draw.run();
            } finally {
                closeWindow(family ? outputs.targetSlots() : List.of(), depth);
            }
            return true;
        } finally {
            pass.images.releaseWorldStorage();
        }
    }

    /** Opens a window on colortex0 alone, as the world's image. */
    private boolean beginWorldWindow() {
        if (PackGeometryContext.active() || pass.shadowPass.shadowPassActive || pass.targets.hdrFramebuffer == null) {
            return false;
        }
        Renderer.getInstance().endRenderPass();
        PackGeometryContext.beginGeometry(List.of(pass.targets.hdrFramebuffer.getColorAttachment()),
                pass.targets.hdrFramebuffer.getDepthAttachment());
        return true;
    }

    /**
     * Opens the pack's attachment window around a geometry family draw, binding its declared targets with the
     * shared depth. True only when this call opened it; the caller closes exactly what it opened.
     */
    public boolean beginPackFamilyWindow(PackPipelines.PackEntity family) {
        return family != null && beginPackFamilyWindow(family.outputPlan());
    }

    public boolean beginPackFamilyWindow(GeometryOutputPlan outputs) {
        if (outputs == null || !outputs.requiresDynamicAttachments() || pass.shadowPass.shadowPassActive
                || !targetsReady()) {
            return false;
        }
        if (PackGeometryContext.active()) {
            return false;
        }
        try {
            VulkanImage hdrColor = pass.targets.hdrFramebuffer.getColorAttachment();
            Renderer.getInstance().endRenderPass();
            pass.packPostTargets.beginGeometry(Renderer.getCommandBuffer(), hdrColor, outputs.targetSlots(),
                    outputs.snapshotTargets());
            PackGeometryContext.beginGeometry(windowColors(outputs), pass.targets.hdrFramebuffer.getDepthAttachment());
            return true;
        } catch (RuntimeException failure) {
            pass.packPostTargets.abortGeometry(pass.targets.hdrFramebuffer.getColorAttachment());
            pass.currentFramebuffer = pass.targets.hdrFramebuffer;
            pass.rebindMainTarget();
            pass.logPackRuntimeFailure("family-begin", failure);
            return false;
        }
    }

    private boolean targetsReady() {
        return pass.session.packTargetResourcesReady && pass.targets.hdrFramebuffer != null
                && pass.targets.hdrFramebuffer.getDepthAttachment() != null && pass.packPostTargets.isConfigured();
    }

    /** A window's colour attachments: the program's targets, then DLSS's object motion when it writes it. */
    List<VulkanImage> windowColors(GeometryOutputPlan outputs) {
        List<VulkanImage> colors = new ArrayList<>(pass.packPostTargets.geometryAttachments(outputs.targetSlots()));
        if (outputs.objectMotion()) colors.add(pass.upscale.objectMotionTarget());
        return colors;
    }

    /** The render pass of the window for {@code outputs}; null when it cannot open. */
    ChimeraRenderingPass renderPass(GeometryOutputPlan outputs) {
        if (!targetsReady()) return null;
        List<VulkanImage> colors = windowColors(outputs);
        // DLSS's motion target, when it could not be allocated
        if (colors.contains(null)) return null;
        // the world's GL row order
        return ChimeraRenderingPass.of(colors.stream().mapToInt(image -> image.format).toArray(),
                pass.targets.hdrFramebuffer.getDepthAttachment().format, true);
    }

    /** Commits the family window's auxiliary outputs and reopens the HDR pass. */
    public void endPackFamilyWindow(PackPipelines.PackEntity family) {
        if (family != null) endPackFamilyWindow(family.outputPlan());
    }

    public void endPackFamilyWindow(GeometryOutputPlan outputs) {
        if (outputs == null || !outputs.requiresDynamicAttachments()
                || !PackGeometryContext.active() || pass.shadowPass.shadowPassActive) {
            return;
        }
        closeWindow(outputs.targetSlots(), null);
    }

    /** Closes a window on {@code targets}, and leaves {@code sampled} as an image to sample unless it is null. */
    private void closeWindow(List<Integer> targets, VulkanImage sampled) {
        try {
            Renderer.getInstance().endRenderPass();
            PackGeometryContext.close();
            if (sampled != null) {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    new ImageLayoutBatch(stack, 1).add(sampled, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                            .record(Renderer.getCommandBuffer());
                }
            }
            if (!targets.isEmpty()) {
                pass.packPostTargets.commitGeometry(targets, pass.targets.hdrFramebuffer.getColorAttachment());
            }
            pass.currentFramebuffer = pass.targets.hdrFramebuffer;
            pass.rebindMainTarget();
        } catch (RuntimeException failure) {
            pass.packPostTargets.abortGeometry(pass.targets.hdrFramebuffer.getColorAttachment());
            pass.logPackRuntimeFailure("family-commit", failure);
            if (PackGeometryContext.active()) PackGeometryContext.close();
            pass.rebindMainTarget();
        }
    }

    /** Prepares the terrain or water program's images before a terrain layer draws (prepareProgramImages). */
    void beginPackResourceWindow(TerrainRenderType renderType) {
        if (pass.shadowPass.shadowPassActive || !ChimeraRenderer.segmentsActive()) return;
        PackPipelines.PackTerrain terrain = switch (renderType) {
            case SOLID, CUTOUT_MIPPED, CUTOUT -> pass.pipelines.terrainRoute;
            case TRANSLUCENT -> pass.pipelines.waterRoute;
            default -> null;
        };
        if (terrain == null) return;
        pass.images.prepareProgramImages(terrain.pipeline());
    }

    /** Binds the terrain or water program's images for one layer, after renderSectionLayer put the atlas in slot 0. */
    public void bindTerrainImagesAfterSelector(TerrainRenderType renderType) {
        if (pass.shadowPass.shadowPassActive) return;
        boolean translucent = renderType == TerrainRenderType.TRANSLUCENT;
        PackPipelines.PackTerrain terrain = translucent ? pass.pipelines.waterRoute : pass.pipelines.terrainRoute;
        if (terrain == null || translucent && pass.packTranslucentSuspended) {
            // the fixed pipeline draws this layer; Reforged has just rebound unit 3, the shadow map slot, to the
            // missing texture
            pass.shadowPass.shadowMap.bindShadowTexture();
            return;
        }
        restorePackResourceWindow();
        // capture the atlas before the transaction; the resolver never reads slot state mid-draw
        DrawMaterialContext drawContext = DrawMaterialContext.captureLive();
        pass.packGeometryBindings = pass.images.bindProgramImages(terrain.pipeline(),
                pass.packPostTargets.worldImages(), pass.targets.hdrFramebuffer.getColorAttachment(),
                drawContext);
        if (pass.packGeometryBindings.containsSlot(0)) {
            ChimeraTextureBindingState.bindTerrainAtlas(VTextureSelector.getImage(0));
        }
    }

    /** Restores host selector values after a guarded terrain draw. */
    void restorePackResourceWindow() {
        if (pass.packGeometryBindings != null) {
            pass.packGeometryBindings.close();
            pass.packGeometryBindings = null;
        }
    }
}
