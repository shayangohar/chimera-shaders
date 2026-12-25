// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.render.DepthFirst.Turn;
import net.vulkanmod.vulkan.VRenderSystem;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.shader.PipelineState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class DepthFirstTest {
    private static final int EVERY_COLOUR = 15;
    private static final String TODAY = "ONLY LEQUAL writes colours";
    private final List<String> drawn = new ArrayList<>();
    private final List<String> told = new ArrayList<>();

    /** Pipelines without a device: null stands for each, which only the turn tells apart. */
    private final class Fake implements DepthFirst.Pipelines {
        private boolean built = true;
        private final Set<Integer> unready = new HashSet<>();

        @Override
        public GraphicsPipeline whole() {
            return null;
        }

        @Override
        public boolean built() {
            return built;
        }

        @Override
        public GraphicsPipeline depth() {
            return null;
        }

        @Override
        public boolean ready(GraphicsPipeline pipeline) {
            return !unready.contains(VRenderSystem.depthFun);
        }

        @Override
        public void begin(Turn turn) {
            told.add("+" + turn);
        }

        @Override
        public void end(Turn turn) {
            told.add("-" + turn);
        }
    }

    @BeforeEach
    void solidTerrainState() {
        VRenderSystem.depthTest = true;
        VRenderSystem.depthMask = true;
        VRenderSystem.depthFun = GL11.GL_LEQUAL;
        VRenderSystem.colorMask = EVERY_COLOUR;
        PipelineState.blendInfo.enabled = false;
    }

    @AfterEach
    void leavesNothingBehind() {
        assertEquals(Turn.ONLY, DepthFirst.turn());
        assertFalse(DepthFirst.goesOn() || DepthFirst.drawsAgain());
        assertEquals(EVERY_COLOUR, VRenderSystem.colorMask);
        solidTerrainState();
    }

    private void layer() {
        DepthFirst.pipeline(null);
        String compare = switch (VRenderSystem.depthFun) {
            case GL11.GL_EQUAL -> " EQUAL";
            case GL11.GL_LESS -> " LESS";
            default -> " LEQUAL";
        };
        drawn.add(DepthFirst.turn() + compare + (VRenderSystem.depthMask ? " writes" : "")
                + (VRenderSystem.colorMask == 0 ? "" : " colours"));
    }

    private List<String> draw(DepthFirst.Pipelines pipelines, List<Turn> turns) {
        drawn.clear();
        told.clear();
        DepthFirst.draw(pipelines, turns, this::layer);
        return List.copyOf(drawn);
    }

    @Test
    void coloursGoWhereTheDepthIsEqual() {
        assertEquals(List.of("DEPTH LEQUAL writes", "COLOUR EQUAL colours"), draw(new Fake(), DepthFirst.FIRST));
        assertEquals(List.of("DEPTH LEQUAL writes", "COLOUR EQUAL colours", "CHECK_COLOUR LESS colours"),
                draw(new Fake(), DepthFirst.FIRST_CHECKED));
        assertEquals(List.of("+DEPTH", "-DEPTH", "+COLOUR", "-COLOUR", "+CHECK_COLOUR", "-CHECK_COLOUR"), told);
    }

    @Test
    void theProofShowsTodaysPicture() {
        assertEquals(List.of(TODAY, "CHECK_DEPTH LESS"), draw(new Fake(), DepthFirst.TODAY_CHECKED));
        assertEquals(List.of("DEPTH LEQUAL writes", "CHECK_COLOUR LESS colours", TODAY),
                draw(new Fake(), DepthFirst.DEPTH_CHECKED));
    }

    @Test
    void aLayerIsDrawnOnceUntilEveryVariantIsReady() {
        assertEquals(List.of(TODAY), draw(null, DepthFirst.FIRST));
        Fake pipelines = new Fake();
        pipelines.built = false;
        assertEquals(List.of(TODAY), draw(pipelines, DepthFirst.FIRST));
        pipelines.built = true;
        for (int function : new int[] {GL11.GL_LEQUAL, GL11.GL_EQUAL, GL11.GL_LESS}) {
            pipelines.unready.add(function);
            assertEquals(List.of(TODAY), draw(pipelines, DepthFirst.FIRST));
            pipelines.unready.clear();
        }
        assertEquals(List.of(), told);
        assertEquals(2, draw(pipelines, DepthFirst.FIRST).size());
    }

    @Test
    void aLayerThatBeganWithItsDepthGetsItsColours() {
        Fake pipelines = new Fake();
        DepthFirst.draw(pipelines, DepthFirst.FIRST, () -> {
            layer();
            // such as a switch turned off, or a variant lost, in the middle of the layer
            pipelines.built = false;
            pipelines.unready.add(GL11.GL_EQUAL);
        });
        assertTrue(drawn.contains("COLOUR EQUAL colours"), drawn.toString());
    }

    @Test
    void aStateThatKeepsMoreThanTheNearestSurfaceIsDrawnOnce() {
        PipelineState.blendInfo.enabled = true;
        assertEquals(1, draw(new Fake(), DepthFirst.FIRST).size());
        PipelineState.blendInfo.enabled = false;
        VRenderSystem.depthMask = false;
        assertEquals(1, draw(new Fake(), DepthFirst.FIRST).size());
        VRenderSystem.depthMask = true;
        VRenderSystem.depthFun = GL11.GL_ALWAYS;
        assertEquals(1, draw(new Fake(), DepthFirst.FIRST).size());
    }

    @Test
    void onlyTheFirstTurnsDrawsAreKept() {
        List<String> kept = new ArrayList<>();
        Runnable layer = () -> {
            DepthFirst.pipeline(null);
            kept.add(DepthFirst.goesOn() + " " + DepthFirst.drawsAgain());
        };
        DepthFirst.draw(new Fake(), DepthFirst.FIRST_CHECKED, layer);
        assertEquals(List.of("true false", "false true", "false true"), kept);
        kept.clear();
        DepthFirst.draw(new Fake(), DepthFirst.TODAY, layer);
        assertEquals(List.of("false false"), kept, "nothing comes after it");
    }

    @Test
    void aLayerLeavesTheStateItEndsWith() {
        VRenderSystem.depthFun = GL11.GL_ALWAYS;
        DepthFirst.draw(new Fake(), DepthFirst.FIRST, () -> {
            VRenderSystem.depthFun = GL11.GL_LEQUAL;
            DepthFirst.pipeline(null);
        });
        assertEquals(GL11.GL_LEQUAL, VRenderSystem.depthFun, "the layer's own, not what came before it");
    }

    @Test
    void aLayerThatAsksForNoPipelineRunsOnce() {
        assertFalse(DepthFirst.draw(new Fake(), DepthFirst.FIRST, () -> drawn.add("drawn")));
        assertEquals(List.of("drawn"), drawn);
    }

    @Test
    void aFailedLayerLeavesNoTurnBehind() {
        assertThrows(IllegalStateException.class, () -> DepthFirst.draw(new Fake(), DepthFirst.FIRST, () -> {
            DepthFirst.pipeline(null);
            throw new IllegalStateException();
        }));
    }

    @Test
    void whatWasHeldBackDrawsItsDepthBeforeAnyColour() {
        assertEquals(List.of("DEPTH LEQUAL writes", "REST LEQUAL writes", "COLOUR EQUAL colours"),
                draw(new Fake(), DepthFirst.BOTH));
        assertEquals("CHECK_COLOUR LESS colours", draw(new Fake(), DepthFirst.BOTH_CHECKED).getLast());
        assertFalse(DepthFirst.takes(Turn.REST), "outside a layer");
        List<Boolean> takes = new ArrayList<>();
        DepthFirst.draw(new Fake(), DepthFirst.FIRST, () -> {
            DepthFirst.pipeline(null);
            takes.add(DepthFirst.takes(Turn.REST));
            takes.add(DepthFirst.takes(Turn.COLOUR));
        });
        assertEquals(List.of(false, true, false, true), takes);
    }
}
