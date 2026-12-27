// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import net.chimera.upscale.UpscaleBench;
import net.chimera.upscale.UpscaleBench.Run;
import net.chimera.upscale.UpscaleBench.Scene;
import net.chimera.upscale.UpscaleJitter;
import net.chimera.upscale.UpscaleQuality;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;

import static net.chimera.upscale.UpscaleBench.CYCLE;
import static net.chimera.upscale.UpscaleBench.DISPLAY_HEIGHT;
import static net.chimera.upscale.UpscaleBench.DISPLAY_WIDTH;
import static net.chimera.upscale.UpscaleBench.RENDER_HEIGHT;
import static net.chimera.upscale.UpscaleBench.RENDER_WIDTH;
import static net.chimera.upscale.UpscaleBench.error;
import static net.chimera.upscale.UpscaleBench.reference;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.system.MemoryUtil.memAddress;
import static org.lwjgl.vulkan.VK10.*;

/** Which way AMD's FSR reads what Chimera passes, on a real GPU, each shown against the same input passed wrongly. */
final class FsrConventionTest {
    /** How much worse a wrong input must be; FSR rebuilds stripes this fine less well than DLSS. */
    private static final double WORSE = 1.3;
    /** The hovering square's side and how far it moves a frame, in display pixels. */
    private static final int SQUARE = 240;
    private static final int STEP = 6;

    @Test
    void jitterIsTheContentsShift() {
        try (FsrTestDevice device = new FsrTestDevice("fsr-jitter"); UpscaleBench bench = bench(device,
                VK_FORMAT_R8G8B8A8_UNORM, false)) {
            bench.assertJitterIsTheContentsShift(WORSE);
        }
    }

    @Test
    void motionPointsToLastFrame() {
        try (FsrTestDevice device = new FsrTestDevice("fsr-motion"); UpscaleBench bench = bench(device,
                VK_FORMAT_R8G8B8A8_UNORM, false)) {
            bench.assertMotionPointsToLastFrame(WORSE);
        }
    }

    /** Depth is near at 0 and far at 1: turned over, a square passing before a far wall smears at its edges. */
    @Test
    void depthIsNearAtZero() {
        try (FsrTestDevice device = new FsrTestDevice("fsr-depth"); UpscaleBench bench = bench(device,
                VK_FORMAT_R8G8B8A8_UNORM, false)) {
            double right = squareError(bench, false);
            double turned = squareError(bench, true);
            System.out.printf("[chimera] FSR error by depth near-at-0=%.4f near-at-1=%.4f%n", right, turned);
            assertTrue(turned > 1.1 * right, "depth turned over is no worse: " + turned + " and " + right);
        }
    }

    @Test
    void aJoinedDepthReadsAsTheWorlds() {
        try (FsrTestDevice device = new FsrTestDevice("fsr-joined"); UpscaleBench bench = bench(device,
                VK_FORMAT_R8G8B8A8_UNORM, false)) {
            bench.assertJoinedDepthReadsAsTheWorlds();
        }
    }

    /** The error in a band around the moving square's edges. */
    private static double squareError(UpscaleBench bench, boolean turned) {
        Scene scene = (frame, x, y, sample) -> {
            double left = 300 + STEP * frame;
            boolean square = x >= left && x < left + SQUARE && y >= 200 && y < 200 + SQUARE;
            sample.grey(square ? UpscaleBench.pattern(x - left, y) : UpscaleBench.pattern(y, x) * 0.5);
            // window depth of 3 and 60 blocks between planes at 0.05 and 512
            double depth = square ? windowDepth(3) : windowDepth(60);
            sample.depth = turned ? 1 - depth : depth;
            sample.motionX = square ? -STEP / 2.0 : 0;
        };
        float[] output = bench.play(Run.RIGHT, scene);
        int left = 300 + STEP * (CYCLE - 1);
        double[] reference = reference(scene, CYCLE - 1);
        return error(output, reference, left - 24, 200, left + 8, 200 + SQUARE)
                + error(output, reference, left + SQUARE - 8, 200, left + SQUARE + 8, 200 + SQUARE);
    }

    private static double windowDepth(double distance) {
        return 512 * (distance - 0.05) / (distance * (512 - 0.05));
    }

    /** A reset drops the detail the frames before it built up. */
    @Test
    void aResetDropsTheFramesBefore() {
        Scene still = UpscaleBench.panning(0, 0, 0, 0);
        double[] reference = reference(still, 0);
        try (FsrTestDevice device = new FsrTestDevice("fsr-reset"); UpscaleBench bench = bench(device,
                VK_FORMAT_R8G8B8A8_UNORM, false)) {
            double kept = error(bench.play(Run.RIGHT, still), reference);
            double reset = error(bench.play(new Run(CYCLE, 1, 1, frame -> frame % (CYCLE - 1) == 0, 0), still),
                    reference);
            System.out.printf("[chimera] FSR error kept=%.4f reset-on-the-last-frame=%.4f%n", kept, reset);
            assertTrue(reset > WORSE * kept, "a reset changes nothing: " + reset + " and " + kept);
        }
    }

    /** Flat colours come out as they went in and where they were, in every format Chimera hands over; alpha as 1. */
    @Test
    void coloursKeepTheirRangeAndPlace() {
        try (FsrTestDevice device = new FsrTestDevice("fsr-colour")) {
            for (int format : new int[] {VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_A2B10G10R10_UNORM_PACK32}) {
                quadrants(device, format, false, new double[][] {{0.8, 0.1, 0.1}, {0.1, 0.8, 0.1}, {0.1, 0.1, 0.8},
                        {0.6, 0.6, 0.6}});
            }
            for (int format : new int[] {VK_FORMAT_R16G16B16A16_SFLOAT, VK_FORMAT_B10G11R11_UFLOAT_PACK32,
                    VK_FORMAT_R32G32B32A32_SFLOAT}) {
                quadrants(device, format, true, new double[][] {{40, 2, 2}, {0.05, 1.5, 0.05}, {0.02, 0.02, 0.4},
                        {8, 8, 8}});
            }
        }
    }

    private static void quadrants(FsrTestDevice device, int format, boolean hdr, double[][] colours) {
        Scene scene = (frame, x, y, sample) -> {
            int quadrant = (y < DISPLAY_HEIGHT / 2.0 ? 0 : 2) + (x < DISPLAY_WIDTH / 2.0 ? 0 : 1);
            System.arraycopy(colours[quadrant], 0, sample.colour, 0, 3);
        };
        try (UpscaleBench bench = bench(device, format, hdr)) {
            float[] output = bench.play(Run.RIGHT, scene);
            for (int quadrant = 0; quadrant < 4; quadrant++) {
                int x = DISPLAY_WIDTH / 4 + quadrant % 2 * DISPLAY_WIDTH / 2;
                int y = DISPLAY_HEIGHT / 4 + quadrant / 2 * DISPLAY_HEIGHT / 2;
                int at = (y * DISPLAY_WIDTH + x) * 4;
                for (int channel = 0; channel < 3; channel++) {
                    double expected = colours[quadrant][channel];
                    assertEquals(expected, output[at + channel], 0.01 + 0.04 * expected,
                            "format " + format + " quadrant " + quadrant + " channel " + channel);
                }
                assertEquals(1, output[at + 3], 0.0, "alpha in format " + format);
            }
        }
    }

    /** The slider's top sharpens and its bottom doesn't. */
    @Test
    void theSharpnessSharpens() {
        Scene soft = (frame, x, y, sample) -> sample.grey(0.5 + 0.2 * Math.sin(x / 4) * Math.sin(y / 4));
        try (FsrTestDevice device = new FsrTestDevice("fsr-sharpness"); UpscaleBench bench = bench(device,
                VK_FORMAT_R8G8B8A8_UNORM, false)) {
            double off = contrast(bench.play(Run.RIGHT, soft));
            double full = contrast(bench.play(new Run(CYCLE, 1, 1, frame -> frame == 0, 1), soft));
            System.out.printf("[chimera] FSR contrast sharpness-0=%.4f sharpness-1=%.4f%n", off, full);
            assertTrue(full > 1.05 * off, "no sharper: " + full + " and " + off);
        }
    }

    /** The mean step between neighbouring pixels of a row. */
    private static double contrast(float[] output) {
        double sum = 0;
        for (int pixel = 1; pixel < DISPLAY_WIDTH * DISPLAY_HEIGHT; pixel++) {
            sum += Math.abs(output[pixel * 4] - output[pixel * 4 - 4]);
        }
        return sum / (DISPLAY_WIDTH * DISPLAY_HEIGHT);
    }

    /** The render sizes and the jitter Chimera works out itself are what AMD's library answers. */
    @Test
    void sizesAndJitterAreAmds() {
        UpscaleQuality[] amds = {UpscaleQuality.DLAA, UpscaleQuality.QUALITY, UpscaleQuality.BALANCED,
                UpscaleQuality.PERFORMANCE, UpscaleQuality.ULTRA_PERFORMANCE};
        try (FsrTestDevice device = new FsrTestDevice("fsr-queries")) {
            for (int[] window : new int[][] {{1920, 1080}, {2560, 1440}, {3440, 1440}, {1366, 768}, {853, 479}}) {
                for (int mode = 0; mode < amds.length; mode++) {
                    int[] size = renderSize(device, window[0], window[1], mode);
                    assertEquals(size[0], Fsr.renderSize(window[0], amds[mode]), window[0] + " " + amds[mode]);
                    assertEquals(size[1], Fsr.renderSize(window[1], amds[mode]), window[1] + " " + amds[mode]);
                    int phases = phases(device, size[0], window[0]);
                    assertEquals(phases, UpscaleJitter.phases(window[0], size[0]), 1, "phases for " + amds[mode]);
                }
            }
            for (int index = 0; index < CYCLE; index++) {
                float[] amd = jitter(device, index);
                float[] ours = UpscaleJitter.offset(index, CYCLE);
                assertEquals(amd[0], ours[0], 1e-6F, "x of phase " + index);
                assertEquals(amd[1], ours[1], 1e-6F, "y of phase " + index);
            }
        }
    }

    /** ffxQueryDescUpscaleGetRenderResolutionFromQualityMode. */
    private static int[] renderSize(FsrTestDevice device, int width, int height, int mode) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer out = stack.callocInt(2);
            device.api.query("the render size", query(device, stack, 48, 0x00010003L).number(width).number(height)
                    .number(mode).pointer(memAddress(out)).pointer(memAddress(out, 1)).address());
            return new int[] {out.get(0), out.get(1)};
        }
    }

    /** ffxQueryDescUpscaleGetJitterPhaseCount. */
    private static int phases(FsrTestDevice device, int renderWidth, int displayWidth) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer out = stack.callocInt(1);
            device.api.query("the phase count", query(device, stack, 32, 0x00010004L).number(renderWidth)
                    .number(displayWidth).pointer(memAddress(out)).address());
            return out.get(0);
        }
    }

    /** ffxQueryDescUpscaleGetJitterOffset. */
    private static float[] jitter(FsrTestDevice device, int index) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FloatBuffer out = stack.callocFloat(2);
            device.api.query("the jitter", query(device, stack, 40, 0x00010005L).number(index).number(CYCLE)
                    .pointer(memAddress(out)).pointer(memAddress(out, 1)).address());
            return new float[] {out.get(0), out.get(1)};
        }
    }

    /** A query that names its device, and Chimera's version of the upscaler, through its chain. */
    private static FsrStruct query(FsrTestDevice device, MemoryStack stack, int size, long type) {
        long override = FsrApi.override(stack.ncalloc(8, 1, FsrApi.OVERRIDE_BYTES), 0, device.version);
        long backend = device.api.backend(stack.ncalloc(8, 1, FsrApi.BACKEND_BYTES), override);
        return new FsrStruct(stack.ncalloc(8, 1, size), size, type, backend);
    }

    private static UpscaleBench bench(FsrTestDevice device, int format, boolean hdr) {
        return new UpscaleBench(device.gpu, format, () -> FsrContext.create(device.api, device.version, RENDER_WIDTH,
                RENDER_HEIGHT, DISPLAY_WIDTH, DISPLAY_HEIGHT, hdr));
    }
}
