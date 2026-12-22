// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import com.mojang.blaze3d.vertex.VertexFormat;
import net.chimera.render.shader.ChimeraEntityBridge;
import net.chimera.render.shader.ChimeraTerrainPipelines;
import net.chimera.render.shader.PackGeometryContext;
import net.chimera.shaderpack.ObjectMotionOutput;
import net.chimera.shaderpack.PackDescriptorLayout;
import net.chimera.shaderpack.PackPipelines;
import net.chimera.shaderpack.SelectorNamespace;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.framebuffer.MainDepthSnapshot;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.texture.VTextureSelector;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.lwjgl.system.MemoryStack;

import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;

/**
 * Draws see-through parts in exact depth order. {@link #find} takes the depths of the nearest {@link #COUNT} at each
 * pixel, one image a layer, each past the one before. {@link #draw} then draws the parts once a layer, from the
 * farthest to the nearest, where their depth equals it, so they blend in order whatever order they are listed in.
 * What lies behind translucent terrain draws before it ({@link #behindSurface}) and the rest after, so parts show
 * through a water surface from either side.
 */
public final class DepthLayers {
    /** A part behind this many others at a pixel is not drawn there. */
    static final int COUNT = 4;

    private final ChimeraMainPass pass;
    /** The layers, nearest first, then the surface. */
    private final List<VulkanImage> images = new ArrayList<>();
    private final List<DepthSampleView> views = new ArrayList<>();
    private final DepthSampleView worldView = new DepthSampleView();
    private boolean behind;

    DepthLayers(ChimeraMainPass pass) {
        this.pass = pass;
    }

    /** Whether only what lies behind translucent terrain draws now. */
    public boolean behind() {
        return behind;
    }

    /**
     * Runs {@code parts} for what lies behind the translucent terrain that {@code terrain} is about to draw, once
     * its depth is known: not while its program for that compiles, or where the pack has none.
     */
    public void behindSurface(Runnable terrain, Runnable parts) {
        GraphicsPipeline depth = surfaceProgram();
        if (depth == null) return;
        fit();
        pass.prepareProgramImages(depth);
        ChimeraTerrainPipelines.drawTranslucentWith(depth);
        try {
            window(() -> {
                into(surface(), true, null, null);
                terrain.run();
            });
        } finally {
            ChimeraTerrainPipelines.drawTranslucentWith(null);
            pass.windows.restorePackResourceWindow();
        }
        behind = true;
        try {
            parts.run();
        } finally {
            behind = false;
        }
    }

    private GraphicsPipeline surfaceProgram() {
        LaneVariants water = pass.laneVariants(ChimeraEntityBridge.Family.WATER);
        if (water == null) return null;
        SurfaceDepth variant = new SurfaceDepth(ChimeraTerrainPipelines.getTerrainVertexFormat());
        try {
            return water.get(variant, variant, PackPipelines.RoutedPipeline::pipeline);
        } catch (RuntimeException unbuilt) {
            // LaneVariants logged why
            return null;
        }
    }

    /** Translucent terrain's own program, drawing its depth alone. */
    private record SurfaceDepth(VertexFormat format) implements PackPipelines.VertexVariant {
        @Override
        public ObjectMotionOutput.Stages stages(String boundVertex, String boundFragment, int firstBinding) {
            return new ObjectMotionOutput.Stages(boundVertex, "#version 460\nvoid main() {}\n");
        }

        @Override
        public PackDescriptorLayout descriptors(PackDescriptorLayout program, int firstBinding) {
            return program;
        }

        @Override
        public boolean depthOnly() {
            return true;
        }

        @Override
        public String toString() {
            return "the depth of translucent terrain";
        }
    }

    /** {@code depths} draws the parts' depth alone, where it lies between the bounds bound here. */
    public void find(Runnable depths) {
        fit();
        VulkanImage world = world();
        ChimeraDepthViewOverride.bind(world, worldView.ensure(world));
        try {
            window(() -> {
                for (int layer = 0; layer < COUNT; layer++) {
                    into(images.get(layer), true, layer > 0 ? images.get(layer - 1) : behind ? surface() : null, world);
                    depths.run();
                }
            });
        } finally {
            ChimeraDepthViewOverride.clear();
        }
    }

    /** {@code parts} draws the parts where their depth equals the layer's, in the lane's window where it has one. */
    public void draw(Runnable parts) {
        Runnable layers = () -> {
            for (int layer = COUNT - 1; layer >= 0; layer--) {
                into(images.get(layer), false, null, null);
                parts.run();
            }
        };
        if (PackGeometryContext.active()) {
            layers.run();
            into(world(), false, null, null);
        } else {
            window(layers);
        }
    }

    /** Has the world's depth show the nearest parts, as when each wrote its own; the terrain's covers those behind. */
    public void settle(Runnable depths) {
        if (behind) return;
        window(() -> {
            into(world(), false, null, null);
            depths.run();
        });
    }

    private VulkanImage world() {
        return pass.targets.hdrFramebuffer.getDepthAttachment();
    }

    private VulkanImage surface() {
        return images.get(COUNT);
    }

    /** Runs {@code body} in a window on the world's colour alone. */
    private void window(Runnable body) {
        Renderer.getInstance().endRenderPass();
        PackGeometryContext.beginGeometry(List.of(pass.targets.hdrFramebuffer.getColorAttachment()), world());
        try {
            body.run();
        } finally {
            Renderer.getInstance().endRenderPass();
            PackGeometryContext.close();
            pass.rebindMainTarget();
        }
    }

    /** Has what follows draw against {@code depth}, with the bounds bound; null for none. */
    private void into(VulkanImage depth, boolean clear, VulkanImage nearer, VulkanImage farthest) {
        Renderer.getInstance().endRenderPass();
        PackGeometryContext.useDepth(depth, clear);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ImageLayoutBatch layouts = new ImageLayoutBatch(stack, 2);
            if (nearer != null) layouts.add(nearer, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            if (farthest != null) layouts.add(farthest, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            layouts.record(Renderer.getCommandBuffer());
        }
        bind(SelectorNamespace.NEARER_LAYER_SLOT, nearer);
        bind(SelectorNamespace.FARTHEST_LAYER_SLOT, farthest);
        pass.rebindMainTarget();
    }

    private static void bind(int slot, VulkanImage bound) {
        VTextureSelector.bindTexture(slot, bound == null ? VTextureSelector.getWhiteTexture() : bound);
    }

    /** Makes the images anew when the world's depth has changed size or format. */
    private void fit() {
        VulkanImage world = world();
        if (!images.isEmpty() && images.get(0).width == world.width && images.get(0).height == world.height
                && images.get(0).format == world.format) {
            return;
        }
        cleanUp();
        for (int index = 0; index <= COUNT; index++) {
            VulkanImage image = VulkanImage.createDepthImage(world.format, world.width, world.height,
                    MainDepthSnapshot.depthAttachmentUsage(), false, true);
            DepthSampleView view = new DepthSampleView();
            ChimeraDepthViewOverride.registerOwned(image, view.ensure(image));
            images.add(image);
            views.add(view);
        }
    }

    void cleanUp() {
        images.forEach(ChimeraDepthViewOverride::unregisterOwned);
        views.forEach(DepthSampleView::destroy);
        images.forEach(VulkanImage::free);
        images.clear();
        views.clear();
        worldView.destroy();
    }
}
