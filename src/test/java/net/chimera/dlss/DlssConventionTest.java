// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import net.chimera.testing.GpuImage;
import net.chimera.testing.HeadlessVulkan;
import net.chimera.testing.HostBuffer;
import net.chimera.upscale.UpscaleFrame;
import net.chimera.upscale.UpscaleJitter;
import net.chimera.upscale.UpscalePass;
import net.chimera.upscale.UpscaleQuality;
import net.chimera.upscale.Upscaler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkClearDepthStencilValue;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Which way DLSS reads the jitter and motion vectors Chimera passes. A sharp pattern is sampled on the CPU as the
 * world draws it, in its stored GL rows, for one Halton cycle: with Chimera's signs DLSS must come close to the
 * pattern at display size, and with a sign flipped it must be clearly worse.
 */
final class DlssConventionTest {
    private static final int DISPLAY_WIDTH = 1280;
    private static final int DISPLAY_HEIGHT = 720;
    /** One jitter cycle at Performance, which renders at half the display size: 8 x 2 x 2. */
    private static final int FRAMES = 32;
    /** Display pixels left out at each edge, where DLSS has less to go on. */
    private static final int BORDER = 16;
    /** How much worse a flipped sign must be. */
    private static final double CLEARLY_WORSE = 1.5;

    /**
     * DLSS's jitter is how far the content moved, in render pixels and stored rows: any flipped axis, and DLSS
     * without history, is clearly worse.
     */
    @Test
    void jitterIsTheContentsShift(@TempDir Path data) {
        try (NgxTestDevice device = new NgxTestDevice("dlss-jitter", data); Upscaler upscaler = new Upscaler(device)) {
            double[] reference = reference(0, 0);
            Map<String, Double> errors = new LinkedHashMap<>();
            for (int signX : new int[] {1, -1}) {
                for (int signY : new int[] {1, -1}) {
                    errors.put(signX + "," + signY, error(upscaler.run(signX, signY, 0, 0, 0, 0, true), reference));
                }
            }
            errors.put("no history", error(upscaler.run(1, 1, 0, 0, 0, 0, false), reference));
            assertBest("1,1", "jitter", errors);
        }
    }

    /**
     * DLSS's motion vectors point from a pixel to where its content was last frame, in render pixels: a flipped
     * axis, twice the length, and DLSS without history are clearly worse.
     */
    @Test
    void motionPointsToLastFrame(@TempDir Path data) {
        float panX = 0.6F;
        float panY = -0.8F;
        try (NgxTestDevice device = new NgxTestDevice("dlss-motion", data); Upscaler upscaler = new Upscaler(device)) {
            double[] reference = reference(panX * (FRAMES - 1), panY * (FRAMES - 1));
            Map<String, Double> errors = new LinkedHashMap<>();
            errors.put("back", error(upscaler.run(1, 1, panX, panY, -panX, -panY, true), reference));
            errors.put("forward", error(upscaler.run(1, 1, panX, panY, panX, panY, true), reference));
            errors.put("x forward", error(upscaler.run(1, 1, panX, panY, panX, -panY, true), reference));
            errors.put("y forward", error(upscaler.run(1, 1, panX, panY, -panX, panY, true), reference));
            errors.put("twice back", error(upscaler.run(1, 1, panX, panY, -2 * panX, -2 * panY, true), reference));
            errors.put("no history", error(upscaler.run(1, 1, panX, panY, -panX, -panY, false), reference));
            assertBest("back", "motion", errors);
        }
    }

    /** {@code best}'s error must beat every other's by CLEARLY_WORSE. */
    private static void assertBest(String best, String what, Map<String, Double> errors) {
        System.out.println("[chimera] DLSS error by " + what + " " + format(errors));
        double right = errors.get(best);
        errors.forEach((name, error) -> assertTrue(name.equals(best) || error > CLEARLY_WORSE * right,
                what + " " + name + " is not clearly worse than " + best + ": " + format(errors)));
    }

    /** Hard-edged stripes, one set mostly across each axis, in display pixels and stored rows. */
    static double pattern(double x, double y) {
        boolean across = fraction((x * 0.94 + y * 0.34) / 6.0) < 0.5;
        boolean down = fraction((y * 0.94 - x * 0.34) / 6.0) < 0.5;
        return across ^ down ? 0.85 : 0.15;
    }

    private static double fraction(double value) {
        return value - Math.floor(value);
    }

    /** The pattern moved by {@code shiftX}, {@code shiftY} render pixels, 4x4 supersampled at display size. */
    private static double[] reference(double shiftX, double shiftY) {
        double[] reference = new double[DISPLAY_WIDTH * DISPLAY_HEIGHT];
        for (int y = 0; y < DISPLAY_HEIGHT; y++) {
            for (int x = 0; x < DISPLAY_WIDTH; x++) {
                double sum = 0;
                for (int sub = 0; sub < 16; sub++) {
                    sum += pattern(x + (sub % 4 + 0.5) / 4 - shiftX * 2, y + (sub / 4 + 0.5) / 4 - shiftY * 2);
                }
                reference[y * DISPLAY_WIDTH + x] = sum / 16;
            }
        }
        return reference;
    }

    /** Mean absolute difference from the reference, inside the border. */
    private static double error(double[] output, double[] reference) {
        double sum = 0;
        int count = 0;
        for (int y = BORDER; y < DISPLAY_HEIGHT - BORDER; y++) {
            for (int x = BORDER; x < DISPLAY_WIDTH - BORDER; x++) {
                sum += Math.abs(output[y * DISPLAY_WIDTH + x] - reference[y * DISPLAY_WIDTH + x]);
                count++;
            }
        }
        return sum / count;
    }

    private static String format(Map<String, Double> errors) {
        StringBuilder text = new StringBuilder();
        errors.forEach((key, value) -> text.append(String.format(Locale.ROOT, " %s=%.4f", key, value)));
        return text.toString().trim();
    }

    /** DLSS at Performance into a display-sized output, fed one CPU-drawn frame at a time. */
    private static final class Upscaler implements AutoCloseable {
        private final NgxTestDevice device;
        private final HeadlessVulkan.Device gpu;
        private final int width;
        private final int height;
        private final GpuImage colour;
        private final GpuImage depth;
        private final GpuImage motion;
        private final GpuImage output;
        private final HostBuffer colourUpload;
        private final HostBuffer motionUpload;
        private final HostBuffer readback;

        Upscaler(NgxTestDevice device) {
            this.device = device;
            this.gpu = device.gpu;
            Ngx.RenderSize size = device.ngx.renderSize(DISPLAY_WIDTH, DISPLAY_HEIGHT, UpscaleQuality.PERFORMANCE);
            width = size.width();
            height = size.height();
            assertTrue(width * 2 == DISPLAY_WIDTH && height * 2 == DISPLAY_HEIGHT, "Performance renders at " + size);
            int input = VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;
            try {
                colour = new GpuImage(gpu, VK_FORMAT_R8G8B8A8_UNORM, width, height, input,
                        VK_IMAGE_ASPECT_COLOR_BIT, VK_IMAGE_ASPECT_COLOR_BIT);
                depth = new GpuImage(gpu, VK_FORMAT_D32_SFLOAT_S8_UINT, width, height, input,
                        VK_IMAGE_ASPECT_DEPTH_BIT | VK_IMAGE_ASPECT_STENCIL_BIT, VK_IMAGE_ASPECT_DEPTH_BIT);
                motion = new GpuImage(gpu, VK_FORMAT_R16G16_SFLOAT, width, height, input, VK_IMAGE_ASPECT_COLOR_BIT,
                        VK_IMAGE_ASPECT_COLOR_BIT);
                output = new GpuImage(gpu, VK_FORMAT_R8G8B8A8_UNORM, DISPLAY_WIDTH, DISPLAY_HEIGHT,
                        VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT,
                        VK_IMAGE_ASPECT_COLOR_BIT, VK_IMAGE_ASPECT_COLOR_BIT);
                colourUpload = new HostBuffer(gpu, (long) width * height * 4, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
                motionUpload = new HostBuffer(gpu, (long) width * height * 4, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
                readback = new HostBuffer(gpu, (long) DISPLAY_WIDTH * DISPLAY_HEIGHT * 4,
                        VK_BUFFER_USAGE_TRANSFER_DST_BIT);
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        /**
         * One jitter cycle of the pattern panning by {@code panX}, {@code panY} render pixels a frame, with the
         * jitter's axes passed times their signs and the motion vectors given; without {@code history}, DLSS starts
         * afresh every frame. Returns the last output's red channel, from 0 to 1.
         */
        double[] run(int jitterSignX, int jitterSignY, float panX, float panY, float motionX, float motionY,
                boolean history) {
            fillMotion(motionX, motionY);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkCommandBuffer command = gpu.begin();
                try (DlssFeature feature = DlssFeature.create(device.ngx, command, width, height, DISPLAY_WIDTH,
                        DISPLAY_HEIGHT, UpscaleQuality.PERFORMANCE, Ngx.Preset.AUTO, DlssFeature.DISPLAY_READY)) {
                    gpu.submitAndWait(stack);
                    int outputLayout = VK_IMAGE_LAYOUT_UNDEFINED;
                    assertTrue(UpscaleJitter.phases(DISPLAY_WIDTH, width) == FRAMES, "one cycle at Performance");
                    for (int frame = 0; frame < FRAMES; frame++) {
                        float[] jitter = UpscaleJitter.offset(frame, FRAMES);
                        double jitterX = jitter[0];
                        double jitterY = jitter[1];
                        fillColour(jitterX + panX * frame, jitterY + panY * frame);
                        command = gpu.begin();
                        upload(stack, command, frame == 0);
                        UpscalePass.record(command, feature, new UpscaleFrame(image(colour), image(depth),
                                image(motion), image(output), (float) (jitterX * jitterSignX),
                                (float) (jitterY * jitterSignY), 1, 1, frame == 0 || !history, 0, null),
                                outputLayout);
                        outputLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
                        if (frame == FRAMES - 1) {
                            output.transition(stack, command, outputLayout, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
                            vkCmdCopyImageToBuffer(command, output.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                                    readback.buffer, output.region(stack));
                            HostBuffer.hostReads(stack, command);
                        }
                        gpu.submitAndWait(stack);
                    }
                }
            }
            double[] red = new double[DISPLAY_WIDTH * DISPLAY_HEIGHT];
            for (int index = 0; index < red.length; index++) {
                red[index] = (readback.mapped.get(index * 4) & 0xFF) / 255.0;
            }
            return red;
        }

        /** The pattern as the world draws it with its content moved by {@code shiftX}, {@code shiftY} render pixels. */
        private void fillColour(double shiftX, double shiftY) {
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int value = (int) Math.round(pattern((x + 0.5 - shiftX) * 2, (y + 0.5 - shiftY) * 2) * 255);
                    int at = (y * width + x) * 4;
                    for (int channel = 0; channel < 3; channel++) colourUpload.mapped.put(at + channel, (byte) value);
                    colourUpload.mapped.put(at + 3, (byte) 255);
                }
            }
        }

        private void fillMotion(float x, float y) {
            for (int texel = 0; texel < width * height; texel++) {
                motionUpload.mapped.putShort(texel * 4, Float.floatToFloat16(x));
                motionUpload.mapped.putShort(texel * 4 + 2, Float.floatToFloat16(y));
            }
        }

        /** Copies the frame's colour and motion in, and on the first frame clears the depth to mid-range. */
        private void upload(MemoryStack stack, VkCommandBuffer command, boolean first) {
            int from = first ? VK_IMAGE_LAYOUT_UNDEFINED : VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
            colour.transition(stack, command, from, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            motion.transition(stack, command, from, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            vkCmdCopyBufferToImage(command, colourUpload.buffer, colour.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    colour.region(stack));
            vkCmdCopyBufferToImage(command, motionUpload.buffer, motion.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    motion.region(stack));
            colour.transition(stack, command, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            motion.transition(stack, command, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            if (!first) return;
            depth.transition(stack, command, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            vkCmdClearDepthStencilImage(command, depth.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VkClearDepthStencilValue.calloc(stack).depth(0.5f), depth.range(stack));
            depth.transition(stack, command, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        }

        private static UpscaleFrame.Image image(GpuImage image) {
            return NgxTestDevice.image(image);
        }

        @Override
        public void close() {
            for (AutoCloseable made : new AutoCloseable[] {readback, motionUpload, colourUpload, output, motion, depth,
                    colour}) {
                try {
                    if (made != null) made.close();
                } catch (Exception failure) {
                    throw new IllegalStateException(failure);
                }
            }
        }
    }
}
