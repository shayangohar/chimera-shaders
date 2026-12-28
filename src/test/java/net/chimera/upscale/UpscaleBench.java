// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.upscale;

import net.chimera.testing.GpuImage;
import net.chimera.testing.HeadlessVulkan;
import net.chimera.testing.HostBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageBlit;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.*;

/**
 * An upscaler at Performance, half the display's size each way, fed frames drawn on the CPU as the world draws them:
 * jittered, in stored GL rows. A test passes its inputs one way and then wrongly, and the way it reads them shows in
 * how close the output comes to the scene drawn at display size.
 */
public final class UpscaleBench implements AutoCloseable {
    public static final int DISPLAY_WIDTH = 1280;
    public static final int DISPLAY_HEIGHT = 720;
    public static final int RENDER_WIDTH = DISPLAY_WIDTH / 2;
    public static final int RENDER_HEIGHT = DISPLAY_HEIGHT / 2;
    /** One jitter cycle at Performance: 8 x 2 x 2. */
    public static final int CYCLE = 32;
    /** Display pixels left out at each edge, where an upscaler has less to go on. */
    private static final int BORDER = 16;
    private static final UpscaleFrame.View VIEW = new UpscaleFrame.View(0.05F, 512, 1.2F, 16.6F);

    /** What the world shows at a point: its colour, its window depth, and its motion in render pixels. */
    public static final class Sample {
        public final double[] colour = new double[3];
        public double depth = 0.5;
        public double motionX;
        public double motionY;

        public void grey(double value) {
            colour[0] = colour[1] = colour[2] = value;
        }
    }

    /** The world on frame {@code frame} at display pixel {@code x}, {@code y}, in stored rows. */
    public interface Scene {
        void at(int frame, double x, double y, Sample sample);
    }

    /** What a run passes besides the scene: the jitter times its signs, when to start afresh, and the sharpness. */
    public record Run(int frames, int jitterSignX, int jitterSignY, Reset reset, float sharpness) {
        public static final Run RIGHT = new Run(CYCLE, 1, 1, frame -> frame == 0, 0);
        public static final Run NO_HISTORY = new Run(CYCLE, 1, 1, frame -> true, 0);

        public static Run jitter(int signX, int signY) {
            return new Run(CYCLE, signX, signY, frame -> frame == 0, 0);
        }
    }

    public interface Reset {
        boolean at(int frame);
    }

    private final HeadlessVulkan.Device gpu;
    private final Supplier<? extends UpscaleInstance> upscaler;
    /** The scene in half floats, blitted into the format the upscaler takes, and its output back out. */
    private GpuImage drawn;
    private GpuImage colour;
    private GpuImage depth;
    private GpuImage motion;
    private GpuImage output;
    private GpuImage shown;
    private HostBuffer colourUpload;
    private HostBuffer depthUpload;
    private HostBuffer motionUpload;
    private HostBuffer readback;

    /** {@code upscaler} makes one instance for each run, submitting what its creation records. */
    public UpscaleBench(HeadlessVulkan.Device gpu, int format, Supplier<? extends UpscaleInstance> upscaler) {
        this.gpu = gpu;
        this.upscaler = upscaler;
        int sampled = VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;
        try {
            drawn = colour(VK_FORMAT_R16G16B16A16_SFLOAT, RENDER_WIDTH, RENDER_HEIGHT,
                    sampled | VK_IMAGE_USAGE_TRANSFER_SRC_BIT);
            colour = colour(format, RENDER_WIDTH, RENDER_HEIGHT, sampled);
            depth = new GpuImage(gpu, VK_FORMAT_D32_SFLOAT_S8_UINT, RENDER_WIDTH, RENDER_HEIGHT, sampled,
                    VK_IMAGE_ASPECT_DEPTH_BIT | VK_IMAGE_ASPECT_STENCIL_BIT, VK_IMAGE_ASPECT_DEPTH_BIT);
            motion = colour(VK_FORMAT_R16G16_SFLOAT, RENDER_WIDTH, RENDER_HEIGHT, sampled);
            output = colour(format, DISPLAY_WIDTH, DISPLAY_HEIGHT, VK_IMAGE_USAGE_STORAGE_BIT
                    | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT);
            shown = colour(VK_FORMAT_R16G16B16A16_SFLOAT, DISPLAY_WIDTH, DISPLAY_HEIGHT,
                    sampled | VK_IMAGE_USAGE_TRANSFER_SRC_BIT);
            colourUpload = new HostBuffer(gpu, RENDER_WIDTH * RENDER_HEIGHT * 8L, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
            depthUpload = new HostBuffer(gpu, RENDER_WIDTH * RENDER_HEIGHT * 4L, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
            motionUpload = new HostBuffer(gpu, RENDER_WIDTH * RENDER_HEIGHT * 4L, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
            readback = new HostBuffer(gpu, DISPLAY_WIDTH * DISPLAY_HEIGHT * 8L, VK_BUFFER_USAGE_TRANSFER_DST_BIT);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    private GpuImage colour(int format, int width, int height, int usage) {
        return new GpuImage(gpu, format, width, height, usage, VK_IMAGE_ASPECT_COLOR_BIT, VK_IMAGE_ASPECT_COLOR_BIT);
    }

    /** The upscaler's last output for {@code scene}, four channels a pixel. */
    public float[] play(Run run, Scene scene) {
        try (MemoryStack stack = MemoryStack.stackPush(); UpscaleInstance instance = upscaler.get()) {
            int outputLayout = VK_IMAGE_LAYOUT_UNDEFINED;
            for (int frame = 0; frame < run.frames(); frame++) {
                float[] jitter = UpscaleJitter.offset(frame, CYCLE);
                draw(scene, frame, jitter[0], jitter[1]);
                VkCommandBuffer command = gpu.begin();
                upload(stack, command, frame == 0);
                UpscalePass.record(command, instance, new UpscaleFrame(image(colour), image(depth), image(motion),
                        image(output), jitter[0] * run.jitterSignX(), jitter[1] * run.jitterSignY(), 1, 1,
                        run.reset().at(frame), run.sharpness(), VIEW), outputLayout);
                outputLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
                if (frame == run.frames() - 1) read(stack, command);
                gpu.submitAndWait(stack);
            }
        }
        float[] pixels = new float[DISPLAY_WIDTH * DISPLAY_HEIGHT * 4];
        for (int index = 0; index < pixels.length; index++) {
            pixels[index] = Float.float16ToFloat(readback.mapped.getShort(index * 2));
        }
        return pixels;
    }

    /**
     * A depth joined with Distant Horizons' goes as a colour in floats, which reads as the world's own does: the same
     * picture of a square passing before a wall.
     */
    public void assertJoinedDepthReadsAsTheWorlds() {
        Scene passing = (frame, x, y, sample) -> {
            double left = 300 + 6 * frame;
            boolean square = x >= left && x < left + 240;
            sample.grey(square ? pattern(x - left, y) : pattern(y, x) * 0.5);
            sample.depth = square ? 0.98 : 0.9999;
            sample.motionX = square ? -3 : 0;
        };
        float[] world = play(Run.RIGHT, passing);
        depth.close();
        depth = colour(VK_FORMAT_R32_SFLOAT, RENDER_WIDTH, RENDER_HEIGHT,
                VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT);
        float[] joined = play(Run.RIGHT, passing);
        double[] reference = new double[DISPLAY_WIDTH * DISPLAY_HEIGHT];
        for (int pixel = 0; pixel < reference.length; pixel++) reference[pixel] = world[pixel * 4];
        assertEquals(0, error(joined, reference), 5e-4, "the picture with a joined depth");
    }

    /** The scene as the world draws it with its content moved by the jitter, in render pixels. */
    private void draw(Scene scene, int frame, double jitterX, double jitterY) {
        Sample sample = new Sample();
        for (int y = 0; y < RENDER_HEIGHT; y++) {
            for (int x = 0; x < RENDER_WIDTH; x++) {
                scene.at(frame, (x + 0.5 - jitterX) * 2, (y + 0.5 - jitterY) * 2, sample);
                int texel = y * RENDER_WIDTH + x;
                for (int channel = 0; channel < 3; channel++) {
                    colourUpload.mapped.putShort(texel * 8 + channel * 2,
                            Float.floatToFloat16((float) sample.colour[channel]));
                }
                // data a pack may keep in alpha
                colourUpload.mapped.putShort(texel * 8 + 6, Float.floatToFloat16(0.25F));
                depthUpload.mapped.putFloat(texel * 4, (float) sample.depth);
                motionUpload.mapped.putShort(texel * 4, Float.floatToFloat16((float) sample.motionX));
                motionUpload.mapped.putShort(texel * 4 + 2, Float.floatToFloat16((float) sample.motionY));
            }
        }
    }

    private void upload(MemoryStack stack, VkCommandBuffer command, boolean first) {
        int from = first ? VK_IMAGE_LAYOUT_UNDEFINED : VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        copy(stack, command, colourUpload, drawn, first ? VK_IMAGE_LAYOUT_UNDEFINED
                : VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        copy(stack, command, depthUpload, depth, from, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        copy(stack, command, motionUpload, motion, from, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        colour.transition(stack, command, from, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        blit(stack, command, drawn, colour);
        colour.transition(stack, command, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
    }

    private static void copy(MemoryStack stack, VkCommandBuffer command, HostBuffer from, GpuImage to, int before,
            int after) {
        to.transition(stack, command, before, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        vkCmdCopyBufferToImage(command, from.buffer, to.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, to.region(stack));
        to.transition(stack, command, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, after);
    }

    private void read(MemoryStack stack, VkCommandBuffer command) {
        output.transition(stack, command, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        shown.transition(stack, command, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        blit(stack, command, output, shown);
        shown.transition(stack, command, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        vkCmdCopyImageToBuffer(command, shown.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, readback.buffer,
                shown.region(stack));
        HostBuffer.hostReads(stack, command);
    }

    private static void blit(MemoryStack stack, VkCommandBuffer command, GpuImage from, GpuImage to) {
        VkImageBlit.Buffer blit = VkImageBlit.calloc(1, stack);
        blit.srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
        blit.srcOffsets(1).set(from.width, from.height, 1);
        blit.dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
        blit.dstOffsets(1).set(to.width, to.height, 1);
        vkCmdBlitImage(command, from.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, to.image,
                VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, blit, VK_FILTER_NEAREST);
    }

    private static UpscaleFrame.Image image(GpuImage image) {
        return new UpscaleFrame.Image(image.view, image.image, image.format, image.width, image.height,
                image.viewAspect);
    }

    /** Hard-edged stripes, one set mostly across each axis, in display pixels and stored rows. */
    public static double pattern(double x, double y) {
        boolean across = fraction((x * 0.94 + y * 0.34) / 6.0) < 0.5;
        boolean down = fraction((y * 0.94 - x * 0.34) / 6.0) < 0.5;
        return across ^ down ? 0.85 : 0.15;
    }

    private static double fraction(double value) {
        return value - Math.floor(value);
    }

    /** The pattern moving {@code panX}, {@code panY} render pixels a frame, passed the motion given. */
    public static Scene panning(double panX, double panY, double motionX, double motionY) {
        return (frame, x, y, sample) -> {
            sample.grey(pattern(x - panX * frame * 2, y - panY * frame * 2));
            sample.motionX = motionX;
            sample.motionY = motionY;
        };
    }

    /** {@code scene}'s frame {@code frame} without jitter, 4x4 supersampled at display size: its red channel. */
    public static double[] reference(Scene scene, int frame) {
        double[] reference = new double[DISPLAY_WIDTH * DISPLAY_HEIGHT];
        Sample sample = new Sample();
        for (int y = 0; y < DISPLAY_HEIGHT; y++) {
            for (int x = 0; x < DISPLAY_WIDTH; x++) {
                double sum = 0;
                for (int sub = 0; sub < 16; sub++) {
                    scene.at(frame, x + (sub % 4 + 0.5) / 4, y + (sub / 4 + 0.5) / 4, sample);
                    sum += sample.colour[0];
                }
                reference[y * DISPLAY_WIDTH + x] = sum / 16;
            }
        }
        return reference;
    }

    /** Mean absolute difference of the red channel from the reference, inside the border. */
    public static double error(float[] output, double[] reference) {
        return error(output, reference, BORDER, BORDER, DISPLAY_WIDTH - BORDER, DISPLAY_HEIGHT - BORDER);
    }

    public static double error(float[] output, double[] reference, int left, int top, int right, int bottom) {
        double sum = 0;
        for (int y = top; y < bottom; y++) {
            for (int x = left; x < right; x++) {
                sum += Math.abs(output[(y * DISPLAY_WIDTH + x) * 4] - reference[y * DISPLAY_WIDTH + x]);
            }
        }
        return sum / ((right - left) * (double) (bottom - top));
    }

    /**
     * The jitter is how far the content moved, in render pixels and stored rows: any flipped axis, and an upscaler
     * without history, is worse by {@code margin}.
     */
    public void assertJitterIsTheContentsShift(double margin) {
        Scene still = panning(0, 0, 0, 0);
        double[] reference = reference(still, 0);
        Map<String, Double> errors = new LinkedHashMap<>();
        for (int signX : new int[] {1, -1}) {
            for (int signY : new int[] {1, -1}) {
                errors.put(signX + "," + signY, error(play(Run.jitter(signX, signY), still), reference));
            }
        }
        errors.put("no history", error(play(Run.NO_HISTORY, still), reference));
        assertBest("1,1", "jitter", errors, margin);
    }

    /**
     * Motion vectors point from a pixel to where its content was last frame, in render pixels: a flipped axis, twice
     * the length, and an upscaler without history are worse by {@code margin}.
     */
    public void assertMotionPointsToLastFrame(double margin) {
        double x = 0.6;
        double y = -0.8;
        double[] reference = reference(panning(x, y, 0, 0), CYCLE - 1);
        Map<String, Double> errors = new LinkedHashMap<>();
        for (Map.Entry<String, double[]> motion : List.of(Map.entry("back", new double[] {-x, -y}),
                Map.entry("forward", new double[] {x, y}), Map.entry("x forward", new double[] {x, -y}),
                Map.entry("y forward", new double[] {-x, y}), Map.entry("twice back", new double[] {-2 * x, -2 * y}))) {
            double[] passed = motion.getValue();
            errors.put(motion.getKey(), error(play(Run.RIGHT, panning(x, y, passed[0], passed[1])), reference));
        }
        errors.put("no history", error(play(Run.NO_HISTORY, panning(x, y, -x, -y)), reference));
        assertBest("back", "motion", errors, margin);
    }

    /** {@code best}'s error must beat every other's by {@code margin}. */
    private static void assertBest(String best, String what, Map<String, Double> errors, double margin) {
        StringBuilder text = new StringBuilder(what);
        errors.forEach((key, value) -> text.append(String.format(Locale.ROOT, " %s=%.4f", key, value)));
        System.out.println("[chimera] error by " + text);
        double right = errors.get(best);
        errors.forEach((name, error) -> assertTrue(name.equals(best) || error > margin * right,
                what + " " + name + " is not clearly worse than " + best + ": " + text));
    }

    @Override
    public void close() {
        for (AutoCloseable made : new AutoCloseable[] {readback, motionUpload, depthUpload, colourUpload, shown, output,
                motion, depth, colour, drawn}) {
            try {
                if (made != null) made.close();
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        }
    }
}
