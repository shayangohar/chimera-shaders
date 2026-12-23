// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.render.shader.PackGeometryContext;
import net.chimera.shaderpack.SelectorNamespace;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.framebuffer.MainDepthSnapshot;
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
 */
public final class DepthLayers {
    /** A part behind this many others at a pixel is not drawn there. The last layer skips clear pixels. */
    static final int COUNT = 4;

    private final ChimeraMainPass pass;
    /** The layers, nearest first. */
    private final List<VulkanImage> images = new ArrayList<>();

    DepthLayers(ChimeraMainPass pass) {
        this.pass = pass;
    }

    /** {@code depths} draws the parts' depth alone, where it lies within the bounds bound here. */
    public void find(Runnable depths) {
        fit();
        window(() -> {
            for (int layer = 0; layer < COUNT; layer++) {
                into(images.get(layer), true, layer == 0 ? null : images.get(layer - 1), world(),
                        // no clear pixel lies nearer than the first layer, so a window frame behind many panes shows
                        layer == COUNT - 1 ? images.get(0) : null);
                depths.run();
            }
        });
    }

    /** {@code parts} draws the parts where their depth equals the layer's, in the lane's window where it has one. */
    public void draw(Runnable parts) {
        Runnable layers = () -> {
            for (int layer = COUNT - 1; layer >= 0; layer--) {
                into(images.get(layer), false);
                parts.run();
            }
        };
        if (PackGeometryContext.active()) {
            layers.run();
        } else {
            window(layers);
        }
    }

    /** Has the world's depth show the nearest parts, as when each wrote its own, but not where they are clear. */
    public void settle(Runnable depths) {
        window(() -> {
            into(world(), false, null, null, images.get(0));
            depths.run();
        });
    }

    private VulkanImage world() {
        return pass.targets.hdrFramebuffer.getDepthAttachment();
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

    /**
     * Has what follows draw against {@code depth}.
     *
     * @param bounds what pack_layer.frag keeps depths within: the nearer layer, the world, and the depth clear pixels
     *               stay in front of; null or left out for none
     */
    private void into(VulkanImage depth, boolean clear, VulkanImage... bounds) {
        Renderer.getInstance().endRenderPass();
        PackGeometryContext.useDepth(depth, clear);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // the depth too: draws wait for earlier ones to it only at a change of layout
            ImageLayoutBatch layouts = new ImageLayoutBatch(stack, bounds.length + 1)
                    .add(depth, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            for (VulkanImage bound : bounds) {
                if (bound != null) layouts.add(bound, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            }
            layouts.record(Renderer.getCommandBuffer());
        }
        for (int i = 0; i < SelectorNamespace.LAYER_BOUND_SLOTS.size(); i++) {
            VulkanImage bound = i < bounds.length ? bounds[i] : null;
            VTextureSelector.bindTexture(SelectorNamespace.LAYER_BOUND_SLOTS.get(i),
                    bound == null ? VTextureSelector.getWhiteTexture() : bound);
        }
        pass.rebindMainTarget();
    }

    /** Makes the images anew when the world's depth has changed size or format. */
    private void fit() {
        VulkanImage world = world();
        if (!images.isEmpty() && images.get(0).width == world.width && images.get(0).height == world.height
                && images.get(0).format == world.format) {
            return;
        }
        cleanUp();
        for (int layer = 0; layer < COUNT; layer++) {
            images.add(VulkanImage.createDepthImage(world.format, world.width, world.height,
                    MainDepthSnapshot.depthAttachmentUsage(), false, true));
        }
    }

    void cleanUp() {
        images.forEach(VulkanImage::free);
        images.clear();
    }
}
