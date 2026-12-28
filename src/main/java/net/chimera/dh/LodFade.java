// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import static org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_SAMPLED_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_TRANSFER_DST_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
import static org.lwjgl.vulkan.VK10.vkCmdCopyImage;

import java.util.ArrayList;
import java.util.List;
import net.chimera.render.ChimeraRasterOrientation;
import net.chimera.render.GpuTimer;
import net.chimera.render.GrownBuffer;
import net.chimera.render.HostPipelineState;
import net.chimera.render.ImageLayoutBatch;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.pass.MainPass;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageCopy;

/**
 * Fades the game's far terrain into the LODs behind it, from a picture of the world kept before that terrain. Distant
 * Horizons asks for the fade too late to begin keeping one, so a frame keeps it if the last one was asked to fade.
 */
final class LodFade {
    static final int BYTES = 160;
    /** Where the fade begins and ends, in near cuts: where LODs are whole, and within the least view distances. */
    private static final float START = 1.5F;
    private static final float END = 1.9F;

    private final ScreenPass pass = new ScreenPass("fade", BYTES, ScreenPass.Blend.OVER, "sampler2D", "sampler2D",
            "sampler2D");
    /** For each frame under way. */
    private final List<GrownBuffer> values = new ArrayList<>();
    /** The world with nothing in it but the sky and LODs. */
    private VulkanImage lods;
    /** Whether {@link #lods} is this frame's. */
    private boolean kept;
    private boolean asked;

    /** @param off whether LODs are drawn a part of a pixel off, so that their edges move from frame to frame */
    record Kind(boolean lodsOnly, boolean off) {}

    static void write(long to, LodFrameValues.View view, Kind kind, int width, int height, boolean bottomUp) {
        LodFrameValues.writeInverse(to, view.clip());
        LodFrameValues.writeInverse(to + 64, view.gameClip());
        LodFrameValues.writePixel(to + 128, width, height, bottomUp);
        MemoryUtil.memPutFloat(to + 136, LodFrameValues.nearCut(view) * START);
        MemoryUtil.memPutFloat(to + 140, LodFrameValues.nearCut(view) * END);
        MemoryUtil.memPutFloat(to + 144, view.worldHeight() - view.cameraHeight());
        MemoryUtil.memPutInt(to + 148, kind.lodsOnly ? 1 : 0);
        MemoryUtil.memPutInt(to + 152, kind.off ? 1 : 0);
    }

    void prepare(int format, boolean bottomUp) {
        pass.prepare(format, bottomUp);
    }

    /** What was kept before is no longer the frame's. */
    void beginFrame() {
        kept = false;
    }

    /** Keeps {@code world} as the LODs left it, with no render pass open. */
    void keep(VulkanImage world, LodFrameValues.View view, Kind kind, boolean bottomUp) {
        if (!asked || (world.getUsage() & VK_IMAGE_USAGE_TRANSFER_SRC_BIT) == 0) {
            rest();
            return;
        }
        asked = false;
        if (lods == null || lods.width != world.width || lods.height != world.height || lods.format != world.format) {
            rest();
            lods = VulkanImage.builder(world.width, world.height).setFormat(world.format)
                    .setUsage(VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT).setLinearFiltering(false)
                    .setClamp(true).createVulkanImage();
        }
        GrownBuffer slot = slot();
        slot.ensure(BYTES);
        write(slot.address(), view, kind, world.width, world.height, bottomUp);
        VkCommandBuffer commands = Renderer.getCommandBuffer();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            new ImageLayoutBatch(stack, 2).add(world, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                    .add(lods, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL).record(commands);
            VkImageCopy.Buffer whole = VkImageCopy.calloc(1, stack);
            whole.srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            whole.dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            whole.extent().set(world.width, world.height, 1);
            vkCmdCopyImage(commands, world.getId(), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, lods.getId(),
                    VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, whole);
            new ImageLayoutBatch(stack, 1).add(world, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL).record(commands);
        }
        kept = true;
    }

    /** Fades what the game drew so far, and leaves VulkanMod's main pass open again. */
    void draw(VulkanImage lodDepth) {
        asked = true;
        if (!kept || !Renderer.isRecording()) return;
        Renderer renderer = Renderer.getInstance();
        MainPass world = renderer.getMainPass();
        VulkanImage depth = world.getDepthAttachment();
        boolean bottomUp = ChimeraRasterOrientation.boundPassGlOriented();
        HostPipelineState state = HostPipelineState.capture();
        GpuTimer.push("distant horizons", "fade");
        VkCommandBuffer commands = Renderer.getCommandBuffer();
        renderer.endRenderPass(commands);
        try {
            pass.draw(world.getColorAttachment(), bottomUp, slot().buffer(), lods, lodDepth, depth);
        } finally {
            state.restore();
            try (MemoryStack stack = MemoryStack.stackPush()) {
                new ImageLayoutBatch(stack, 1).add(depth, VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL)
                        .record(commands);
                PlainLods.attachmentsAgain(stack, commands);
            }
            world.rebindMainTarget();
            GpuTimer.pop("distant horizons", "fade");
        }
    }

    private GrownBuffer slot() {
        int index = Renderer.getCurrentFrame();
        while (values.size() <= index) values.add(new GrownBuffer(false));
        return values.get(index);
    }

    /** Gives the picture back; {@link #keep} makes another. */
    void rest() {
        kept = false;
        if (lods != null) lods.free();
        lods = null;
    }
}
