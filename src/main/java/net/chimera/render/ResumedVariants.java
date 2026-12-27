// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.render.shader.PipelineSide;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.framebuffer.RenderPass;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.shader.PipelineState;

/**
 * Makes the pipeline variants that draws after a break of the main pass need, one a frame and before the first break,
 * be it {@link HiddenTerrain}'s or that of Distant Horizons' terrain. A main pass is entered again as another render
 * pass, for which VulkanMod builds every pipeline anew.
 */
public final class ResumedVariants {
    /** How many frames with terrain may miss no variant in a row before terrain can break the pass. */
    static final int SETTLED_FRAMES = 20;
    /** Once settled, how often a frame looks for new ones, as looking costs each bind a little. */
    private static final int LOOK_FRAMES = 64;
    /** The main pass the variants are for. */
    private static Object pass;
    /** Whether Distant Horizons' terrain is to break the pass. */
    private static boolean wantedForLods;
    private static boolean looking;
    private static boolean terrain;
    private static boolean made;
    private static boolean missing;
    private static int settled;
    private static int frame;

    private ResumedVariants() {}

    /** Whether to get ready for Distant Horizons' terrain too. */
    public static void wantForLods(boolean wanted) {
        wantedForLods = wanted;
    }

    /** Before the frame's {@code mainPass} begins, after any change of it. */
    static void beginFrame(boolean wantedForTerrain, Object mainPass) {
        boolean wanted = wantedForTerrain || wantedForLods;
        // once settled it stays so: what a new kind of draw needs is made early too, but holds nothing up
        if (looking && terrain && !settled()) settled = made || missing ? 0 : settled + 1;
        if (!wanted || mainPass != pass) settled = 0;
        pass = mainPass;
        looking = wanted && (!settled() || frame++ % LOOK_FRAMES == 0);
        terrain = false;
        made = false;
        missing = false;
    }

    /** The frame draws the level's terrain; one that doesn't, such as a menu's, tells nothing of what follows it. */
    static void drawsTerrain() {
        terrain = true;
    }

    public static boolean settled() {
        return settled >= SETTLED_FRAMES;
    }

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
