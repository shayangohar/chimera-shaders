// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.render.shader.PipelineSide;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.framebuffer.RenderPass;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.shader.PipelineState;

/**
 * Makes the pipeline variants that draws after {@link HiddenTerrain}'s break will need, before the first one. A main
 * pass is entered again as another render pass, and VulkanMod builds every pipeline anew for that: all in one frame, if
 * left to the draws. Here each pipeline bound gets its second variant early, one a frame. On the render thread, as the
 * pass can go at a resize. A pack's windows of dynamic rendering stay the same pass and need none.
 */
public final class ResumedVariants {
    /** How long no variant may be missing before terrain can break the pass. */
    private static final int SETTLED_FRAMES = 20;
    /** Once settled, how often a frame looks for new ones, as looking costs each bind a little. */
    private static final int LOOK_FRAMES = 64;
    private static boolean looking;
    private static boolean made;
    private static boolean missing;
    private static int settled;
    private static int frame;

    private ResumedVariants() {}

    static void beginFrame(boolean wanted) {
        // once settled it stays so: what a new kind of draw needs is made early too, but holds nothing up
        if (looking && !settled()) settled = made || missing ? 0 : settled + 1;
        looking = wanted && (!settled() || frame++ % LOOK_FRAMES == 0);
        made = false;
        missing = false;
        if (!wanted) settled = 0;
    }

    static boolean settled() {
        return settled >= SETTLED_FRAMES;
    }

    /** A draw is about to bind {@code pipeline}, its state set. */
    public static void bound(GraphicsPipeline pipeline) {
        if (!looking) return;
        Renderer renderer = Renderer.getInstance();
        RenderPass bound = renderer.getBoundRenderPass();
        if (bound == null) return;
        RenderPass resumed = renderer.getMainPass().resumeRenderPass(bound);
        if (resumed == bound) return;
        PipelineState state = PipelineState.getCurrentPipelineState(resumed);
        if (((PipelineSide.Holder) (Object) pipeline).chimera$holds(state)) return;
        if (made) {
            missing = true;
        } else {
            pipeline.getHandle(state);
            made = true;
        }
    }
}
