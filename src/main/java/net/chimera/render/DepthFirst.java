// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.vulkanmod.vulkan.VRenderSystem;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.shader.PipelineState;
import org.lwjgl.opengl.GL11;

import java.util.List;

/**
 * Draws an opaque terrain layer for its depth and then for its colours where the depth is equal, so a pack's fragment
 * stage works out only the surface that shows. The two pipelines share a vertex stage, but no driver promises to round
 * its positions alike in both, and a pixel is lost where it doesn't. Two more turns look for that: a depth that is
 * neither nearer nor farther in either pipeline makes the very picture one draw would. Render thread only.
 */
public final class DepthFirst {
    /** What the layer's draws going on now are for. */
    public enum Turn {
        /** Depth and colours at once, as without this. */
        ONLY,
        DEPTH,
        /** What {@link HiddenTerrain} kept back from {@link #DEPTH} and then found to show. */
        REST,
        COLOUR,
        /** Passes, if anywhere, where the pipeline for colours is nearer than the {@link #DEPTH} in place. */
        CHECK_COLOUR,
        /** Passes, if anywhere, where the pipeline for depth is nearer than what {@link #ONLY} left. */
        CHECK_DEPTH;

        boolean checks() {
            return this == CHECK_COLOUR || this == CHECK_DEPTH;
        }

        /** Whether the pipeline for depth draws it. */
        private boolean forDepth() {
            return this == DEPTH || this == REST || this == CHECK_DEPTH;
        }

        /** Changes the state VulkanMod picks a pipeline variant by. */
        private void setState() {
            // the check of the colours keeps them, to be as near as can be to what draws them
            if (forDepth()) VRenderSystem.colorMask = 0;
            if (this == COLOUR || checks()) {
                VRenderSystem.depthFun = this == COLOUR ? GL11.GL_EQUAL : GL11.GL_LESS;
                VRenderSystem.depthMask = false;
            }
        }
    }

    static final List<Turn> TODAY = List.of(Turn.ONLY);
    static final List<Turn> FIRST = List.of(Turn.DEPTH, Turn.COLOUR);
    static final List<Turn> FIRST_CHECKED = List.of(Turn.DEPTH, Turn.COLOUR, Turn.CHECK_COLOUR);
    /** With what is hidden left out. */
    static final List<Turn> BOTH = List.of(Turn.DEPTH, Turn.REST, Turn.COLOUR);
    static final List<Turn> BOTH_CHECKED = List.of(Turn.DEPTH, Turn.REST, Turn.COLOUR, Turn.CHECK_COLOUR);
    static final List<Turn> TODAY_CHECKED = List.of(Turn.ONLY, Turn.CHECK_DEPTH);
    /** Today's picture, unless the depth is nearer than it. */
    static final List<Turn> DEPTH_CHECKED = List.of(Turn.DEPTH, Turn.CHECK_COLOUR, Turn.ONLY);

    /** One terrain program's pipelines. */
    interface Pipelines {
        /** The pipeline that draws depth and colours at once. */
        GraphicsPipeline whole();

        /** Whether the other exists. The first call begins the work; if it fails it is not begun again. */
        boolean built();

        GraphicsPipeline depth();

        /** Whether {@code pipeline} can draw in the state set now without waiting. */
        boolean ready(GraphicsPipeline pipeline);

        /** Told before each turn's draws, and after them. */
        void begin(Turn turn);

        void end(Turn turn);
    }

    /** The state a turn changes. */
    private record HostState(int depthFunction, boolean depthWrites, int colours) {
        static HostState now() {
            return new HostState(VRenderSystem.depthFun, VRenderSystem.depthMask, VRenderSystem.colorMask);
        }

        void restore() {
            VRenderSystem.depthFun = depthFunction;
            VRenderSystem.depthMask = depthWrites;
            VRenderSystem.colorMask = colours;
        }
    }

    private static Turn turn = Turn.ONLY;
    /** What the layer about to draw may use and the turns it would take; null once it has chosen. */
    private static Pipelines offered;
    private static List<Turn> wanted;
    /** Null while the layer draws as without this. */
    private static Pipelines chosen;
    /** What the turn's state replaced. */
    private static HostState replaced;

    private DepthFirst() {}

    public static Turn turn() {
        return turn;
    }

    /** Whether {@code later} is among the layer's turns; without any it draws once. */
    static boolean takes(Turn later) {
        return chosen != null && wanted.contains(later);
    }

    /** Whether the layer draws again after the turn going on now, its first. */
    static boolean goesOn() {
        return chosen != null && wanted.size() > 1 && turn == wanted.getFirst();
    }

    /** Whether the layer has drawn already, so that this turn goes by what its first drew. */
    static boolean drawsAgain() {
        return chosen != null && turn != wanted.getFirst();
    }

    /** Runs {@code layer} for each of {@code turns} if {@code pipelines} can draw them, else once. True if it did. */
    static boolean draw(Pipelines pipelines, List<Turn> turns, Runnable layer) {
        offered = pipelines;
        wanted = turns;
        try {
            run(layer);
            // a layer that asked for no pipeline drew something else
            if (chosen == null) return false;
            chosen.end(turn);
            for (Turn later : turns.subList(1, turns.size())) {
                turn = later;
                chosen.begin(later);
                run(layer);
                chosen.end(later);
            }
            return true;
        } finally {
            turn = Turn.ONLY;
            offered = null;
            wanted = null;
            chosen = null;
            TerrainRedraw.forget();
        }
    }

    private static void run(Runnable layer) {
        try {
            layer.run();
        } finally {
            if (replaced != null) replaced.restore();
            replaced = null;
        }
    }

    /**
     * The pipeline for the draws that follow, in place of {@code today}'s, with the turn's state set. The first call
     * decides for the whole layer: by then its state is set, and nothing is recorded yet.
     */
    public static GraphicsPipeline pipeline(GraphicsPipeline today) {
        Pipelines pipelines = offered;
        offered = null;
        if (pipelines != null && pipelines.whole() == today && nearestShows() && pipelines.built()
                && ready(pipelines)) {
            chosen = pipelines;
            turn = wanted.getFirst();
            chosen.begin(turn);
        }
        if (chosen != null) {
            replaced = HostState.now();
            turn.setState();
        }
        return turn.forDepth() ? chosen.depth() : today;
    }

    /** Whether the state set now shows the nearest surface alone. */
    private static boolean nearestShows() {
        return VRenderSystem.depthTest && VRenderSystem.depthMask && VRenderSystem.depthFun == GL11.GL_LEQUAL
                && !PipelineState.BlendState.enable(PipelineState.getBlendState())
                && !PipelineState.StencilState.stencilTest(PipelineState.getStencilState());
    }

    /** All are asked every time, so that workers create them side by side. */
    private static boolean ready(Pipelines pipelines) {
        return ready(pipelines, Turn.DEPTH, pipelines.depth()) & ready(pipelines, Turn.COLOUR, pipelines.whole())
                & ready(pipelines, Turn.CHECK_DEPTH, pipelines.depth())
                & ready(pipelines, Turn.CHECK_COLOUR, pipelines.whole());
    }

    private static boolean ready(Pipelines pipelines, Turn turn, GraphicsPipeline pipeline) {
        HostState host = HostState.now();
        try {
            turn.setState();
            return pipelines.ready(pipeline);
        } finally {
            host.restore();
        }
    }
}
