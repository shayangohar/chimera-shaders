// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.shaderpack.MixinBytecode;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Window-pixel viewports and scissor boxes on a world target rendering smaller than the window. */
final class WorldViewportScaleTest {
    @Test
    void scalesOnlyFromASetLogicalSizeThatDiffers() {
        assertFalse(WorldViewportScale.scales(1707, 960, 0, 0), "no logical size set");
        assertFalse(WorldViewportScale.scales(2560, 1440, 2560, 1440), "same size");
        assertTrue(WorldViewportScale.scales(1707, 960, 2560, 1440));
        assertTrue(WorldViewportScale.scales(2560, 1439, 2560, 1440), "one axis differs");
    }

    /** VulkanMod's own render scale keeps scaling while its pass draws; under Chimera's, only the world target. */
    @Test
    void onlyChimerasPassLimitsScalingToTheWorldTarget() {
        assertTrue(WorldViewportScale.mayScale(false, false), "VulkanMod's pass, its scaled target");
        assertTrue(WorldViewportScale.mayScale(true, true), "Chimera's pass, the world target");
        assertFalse(WorldViewportScale.mayScale(true, false), "Chimera's pass, another target");
    }

    /** The window's full viewport covers the render target exactly at every DLSS ratio, flipped or not. */
    @Test
    void fullViewportCoversTheRenderTarget() {
        int[][] windows = {{1920, 1080}, {2560, 1440}, {3440, 1440}, {3840, 2160}, {1366, 768}, {1023, 577}};
        double[] ratios = {1.0, 1 / 1.5, 1 / 1.72, 0.5, 1 / 3.0};
        for (int[] window : windows) {
            for (double ratio : ratios) {
                int width = (int) Math.round(window[0] * ratio);
                int height = (int) Math.round(window[1] * ratio);
                assertEquals(width, WorldViewportScale.scale(window[0], window[0], width));
                assertEquals(height, WorldViewportScale.scale(window[1], window[1], height));
                assertEquals(-height, WorldViewportScale.scale(-window[1], window[1], height));
            }
        }
    }

    @Test
    void halfwayRoundsAwayFromZeroOnBothSides() {
        // 3 * 1.5 = 4.5: a flipped viewport keeps y = -height
        assertEquals(5, WorldViewportScale.scale(3, 2, 3));
        assertEquals(-5, WorldViewportScale.scale(-3, 2, 3));
    }

    @Test
    void scissorBoxScalesEachEdge() {
        // window 2560x1440 onto 1280x720: GL box x 100..500, y 200..500
        assertArrayEquals(new int[] {50, 470, 200, 150},
                WorldViewportScale.scissor(100, 200, 400, 300, 2560, 1440, 1280, 720, false), "top-down rows");
        assertArrayEquals(new int[] {50, 100, 200, 150},
                WorldViewportScale.scissor(100, 200, 400, 300, 2560, 1440, 1280, 720, true), "bottom-up rows");
        assertArrayEquals(new int[] {0, 0, 1280, 720},
                WorldViewportScale.scissor(0, 0, 2560, 1440, 2560, 1440, 1280, 720, false), "the whole window");
    }

    @Test
    void scissorBoxClampsToTheFramebuffer() {
        assertArrayEquals(new int[] {0, 0, 1280, 720},
                WorldViewportScale.scissor(-400, -400, 9000, 9000, 2560, 1440, 1280, 720, false));
        assertArrayEquals(new int[] {1280, 720, 0, 0},
                WorldViewportScale.scissor(3000, 0, 100, -5, 2560, 1440, 1280, 720, false), "off screen, empty");
        assertArrayEquals(new int[] {0, 720, 1280, 0},
                WorldViewportScale.scissor(0, 0, Integer.MAX_VALUE, 0, 2560, 1440, 1280, 720, false),
                "no overflow past the right edge");
    }

    /** Chimera's own full viewports on the world target go through the helper that knows the window's units. */
    @Test
    void worldTargetBindsSetTheirViewportInWindowUnits() throws IOException {
        for (String[] bind : new String[][] {
                {"net/chimera/render/ChimeraMainPass", "openLevelSegment"},
                {"net/chimera/render/OpaqueDepthCapture", "captureOpaqueDepthBeforeTranslucent"}}) {
            List<AbstractInsnNode> instructions =
                    MixinBytecode.instructionsThrough(MixinBytecode.nativeClass(bind[0]), bind[1]);
            assertTrue(calls(instructions, "net/chimera/render/WorldViewportScale", "setFullViewport"), bind[1]);
            assertFalse(calls(instructions, "net/vulkanmod/vulkan/Renderer", "setViewport"), bind[1]);
        }
        for (String hook : new String[] {"chimera$beginPackGeometry", "chimera$scaleWorldViewports"}) {
            assertTrue(calls(MixinBytecode.instructionsThrough(MixinBytecode.nativeClass(
                            "net/chimera/mixin/ChimeraFramebufferRenderPassMixin"), hook),
                    "net/chimera/render/WorldViewportScale", "afterBind"), hook);
        }
    }

    /**
     * A depth capture can run with nothing bound, and the next draw's bind of the main target restores Reforged's
     * viewport box, scaling it as window pixels; the capture must leave that box alone.
     */
    @Test
    void depthCaptureLeavesTheViewportBox() throws IOException {
        assertFalse(calls(MixinBytecode.instructionsThrough(
                        MixinBytecode.nativeClass("net/chimera/render/PackDepthTargets"), "convert"),
                "net/vulkanmod/vulkan/Renderer", "setViewport"));
    }

    private static boolean calls(List<AbstractInsnNode> instructions, String owner, String name) {
        return instructions.stream().anyMatch(instruction -> instruction instanceof MethodInsnNode call
                && call.owner.equals(owner) && call.name.equals(name));
    }
}
