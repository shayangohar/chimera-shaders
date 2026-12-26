// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.ChimeraMod;
import net.chimera.render.DepthFirst.Turn;
import net.vulkanmod.Initializer;
import net.vulkanmod.render.PipelineManager;
import net.vulkanmod.render.chunk.WorldRenderer;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.Vulkan;
import net.vulkanmod.vulkan.framebuffer.SwapChain;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.util.List;
import java.util.Locale;

/**
 * Chooses how opaque terrain draws while no pack does it: as ever, or with what is hidden left out, whichever takes
 * the GPU less. A pack's is {@link DepthFirstPipelines}' to choose. Render thread only.
 */
public final class HostTerrain {
    private static final int HIDDEN = 1;
    private static final List<String> NAMES = List.of("whole", "without the hidden");
    private static final FastestWay WAYS = new FastestWay(0, HiddenTerrain.WARM_UP);
    private static final TerrainQueries QUERIES = new TerrainQueries();
    private static final TerrainQueries.Program PROGRAM = new TerrainQueries.Program() {
        @Override
        public void checked(Turn turn, int draws, Boolean differed) {
            throw new IllegalStateException("nothing is checked");
        }

        @Override
        public void timed(int way, long ticks) {
            int before = WAYS.fastest();
            WAYS.timed(way, ticks);
            if (WAYS.fastest() != before) {
                ChimeraMod.LOGGER.debug("[chimera] opaque terrain without a pack: {}", WAYS.choice(NAMES));
            }
        }
    };

    private static Object view;
    /** Whether this frame's way was chosen here. */
    private static boolean chosen;
    private static int way;
    private static long frameEnd;

    private HostTerrain() {}

    /** Before the host's own main pass begins, outside any rendering. */
    public static void beginFrame(VkCommandBuffer commands) {
        chosen = false;
        if (Renderer.getInstance().getMainPass() instanceof ChimeraMainPass) return;
        SwapChain window = Vulkan.getSwapChain();
        Object now = List.of(window.getWidth(), window.getHeight(), Initializer.CONFIG.renderScale,
                WorldRenderer.getInstance().getRenderDistance());
        if (!now.equals(view)) {
            view = now;
            WAYS.restart();
            // a resize drops frames that were recorded, whose times never come
            QUERIES.discardFrames();
        }
        // the resumed pass needs its pipelines first
        chosen = HiddenTerrain.wanted() && ResumedVariants.settled();
        if (chosen) choose();
        QUERIES.beginFrame(commands, chosen && WAYS.counts() ? PROGRAM : null);
    }

    private static void choose() {
        WAYS.hold(ChunkReloadTimer.running());
        if (HiddenTerrain.takeCut()) WAYS.cut();
        boolean pays = HiddenTerrain.pays();
        way = WAYS.next(pays ? 1 | 1 << HIDDEN : 1);
        HiddenTerrain.plan(PipelineManager.getTerrainDirectShader(null), null,
                way == HIDDEN || pays && HiddenTerrain.ALWAYS, null);
    }

    /** Draws an opaque layer, and times it in a frame that counts. */
    public static void draw(Runnable layer) {
        if (!QUERIES.measures(PROGRAM)) {
            layer.run();
            return;
        }
        QUERIES.beginLayer();
        layer.run();
        int drawn = HiddenTerrain.culled() ? HIDDEN : 0;
        QUERIES.endLayer(drawn, drawn == way);
    }

    /** A frame is over that waited {@code nanos} on VulkanMod's fences for the GPU. */
    public static void frameWaited(long nanos) {
        long now = System.nanoTime();
        if (chosen && frameEnd != 0) {
            WAYS.frame(nanos, now - frameEnd, WorldRenderer.getInstance().getVisibleSectionsCount());
        }
        frameEnd = now;
    }

    /** For the GPU timer. */
    static String report() {
        return chosen ? String.format(Locale.ROOT, "%n  opaque terrain drawn %s", WAYS.choice(NAMES)) : "";
    }

    /** The device must be idle. */
    static void destroy() {
        QUERIES.destroy();
    }
}
