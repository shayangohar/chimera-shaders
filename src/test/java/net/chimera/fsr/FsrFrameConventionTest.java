// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import net.chimera.framegen.FrameInputs;
import net.chimera.testing.GpuImage;
import net.chimera.testing.HostBuffer;
import net.chimera.upscale.UpscaleFrame;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.lwjgl.system.APIUtil.apiCreateLibrary;
import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Which way AMD's frame generation reads what Chimera passes, on a real GPU without a window: a square crosses a
 * patterned wall, and the frame between two of the game's must show it halfway.
 */
final class FsrFrameConventionTest {
    private static final int WIDTH = 1280;
    private static final int HEIGHT = 720;
    /** Drawn at half the window's size, as under upscaling. */
    private static final int SCALE = 2;
    private static final int RENDER_WIDTH = WIDTH / SCALE;
    private static final int RENDER_HEIGHT = HEIGHT / SCALE;
    private static final int SQUARE = 160;
    /** The square's way each frame, in window pixels, rightwards and down. */
    private static final int STEP_X = 48;
    private static final int STEP_Y = 24;
    private static final int FRAMES = 8;
    /** ffxDispatchDescFrameGeneration, which AMD's swapchain writes in the game. */
    private static final long DISPATCH = 0x00020003;
    private static final int DISPATCH_BYTES = 312;

    /** What a run changes: the motion's signs, and whether an interface is drawn and AMD is shown the frame before. */
    private record Run(int motionX, int motionY, boolean bar, boolean told) {}

    /** The world's frame at a time in frames, as the red, green and blue of a window pixel. */
    private static int world(double time, int x, int y) {
        double left = 200 + STEP_X * time;
        double top = 160 + STEP_Y * time;
        if (x >= left && x < left + SQUARE && y >= top && y < top + SQUARE) {
            return (((int) (x - left) / 20 + (int) (y - top) / 20) % 2 == 0) ? 0xf0f0f0 : 0xd03020;
        }
        return ((x / 40 + y / 40) % 2 == 0) ? 0x303848 : 0x202830;
    }

    private static boolean bar(int x, int y) {
        return y >= 330 && y < 350 && x >= 300 && x < 900 && x / 6 % 2 == 0;
    }

    /** A device with AMD's library on it, and one frame's images. */
    private static final class Stage implements AutoCloseable {
        final FsrTestDevice device;
        final FsrApi.Version version;
        private final GpuImage shown;
        private final GpuImage before;
        private final GpuImage depth;
        private final GpuImage motion;
        private final GpuImage output;
        private final HostBuffer upload;
        private final HostBuffer readback;

        Stage(String name) {
            Path library = FsrTestDevice.sdk().resolve("framegeneration").resolve(
                    "amd_fidelityfx_framegeneration_vk.dll");
            assumeTrue(Files.exists(library), "AMD's frame generation library is in framegeneration");
            // the loader takes a library the process has already
            apiCreateLibrary(library.toString());
            device = new FsrTestDevice(name);
            version = device.api.versions(FsrFrameContext.CREATE).getFirst();
            int in = VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;
            shown = image(VK_FORMAT_B8G8R8A8_UNORM, WIDTH, HEIGHT, in);
            before = image(VK_FORMAT_R8G8B8A8_UNORM, WIDTH, HEIGHT, in | VK_IMAGE_USAGE_STORAGE_BIT);
            depth = image(VK_FORMAT_R32_SFLOAT, RENDER_WIDTH, RENDER_HEIGHT, in | VK_IMAGE_USAGE_STORAGE_BIT);
            motion = image(VK_FORMAT_R16G16_SFLOAT, RENDER_WIDTH, RENDER_HEIGHT, in | VK_IMAGE_USAGE_STORAGE_BIT);
            output = image(VK_FORMAT_B8G8R8A8_UNORM, WIDTH, HEIGHT,
                    VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT);
            upload = new HostBuffer(device.gpu, 4L * (2 * WIDTH * HEIGHT + 2 * RENDER_WIDTH * RENDER_HEIGHT),
                    VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
            readback = new HostBuffer(device.gpu, 4L * WIDTH * HEIGHT, VK_BUFFER_USAGE_TRANSFER_DST_BIT);
        }

        private GpuImage image(int format, int width, int height, int usage) {
            return new GpuImage(device.gpu, format, width, height, usage, VK_IMAGE_ASPECT_COLOR_BIT,
                    VK_IMAGE_ASPECT_COLOR_BIT);
        }

        /** The generated frame before the last of {@code run}'s frames, as blue, green, red and alpha bytes. */
        byte[] play(Run run) {
            FrameInputs first = inputs(true);
            FsrFrameContext context = FsrFrameContext.create(device.api, version, first, shown.format);
            try {
                for (int frame = 0; frame < FRAMES; frame++) {
                    draw(run, frame);
                    try (MemoryStack stack = MemoryStack.stackPush()) {
                        VkCommandBuffer command = device.gpu.begin();
                        uploads(stack, command);
                        output.transition(stack, command, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL);
                        FrameInputs inputs = inputs(frame == 0);
                        context.configure(NULL, run.told() ? inputs.colour() : view(before, 0L), frame + 1L);
                        context.prepare(command.address(), inputs, frame + 1L);
                        generate(stack, command, context, frame);
                        output.transition(stack, command, VK_IMAGE_LAYOUT_GENERAL,
                                VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
                        vkCmdCopyImageToBuffer(command, output.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                                readback.buffer, output.region(stack));
                        HostBuffer.hostReads(stack, command);
                        device.gpu.submitAndWait(stack);
                    }
                }
                System.out.println("[chimera] AMD ran generator " + context.running() + " of "
                        + device.api.versions(FsrFrameContext.CREATE));
                byte[] made = new byte[4 * WIDTH * HEIGHT];
                readback.mapped.get(0, made);
                return made;
            } finally {
                context.close();
            }
        }

        /** Writes ffxDispatchDescFrameGeneration as AMD's swapchain does. */
        private void generate(MemoryStack stack, VkCommandBuffer command, FsrFrameContext context, int frame) {
            FsrStruct dispatch = new FsrStruct(stack.ncalloc(8, 1, DISPATCH_BYTES), DISPATCH_BYTES, DISPATCH, NULL)
                    .pointer(command.address()).resource(resource(shown), FsrStruct.COMPUTE_READ)
                    .resource(resource(output), FsrStruct.UNORDERED_ACCESS)
                    .resource(null, 0).resource(null, 0).resource(null, 0)
                    .number(1).flag(frame == 0).number(0).real(0).real(0)
                    .number(0).number(0).number(WIDTH).number(HEIGHT).word(frame + 1L);
            assertEquals("FFX_API_RETURN_OK", FsrApi.result(context.generate(dispatch.address())));
        }

        private static UpscaleFrame.Image resource(GpuImage image) {
            return new UpscaleFrame.Image(image.view, image.image, image.format, image.width, image.height, 0);
        }

        private FrameInputs inputs(boolean reset) {
            FrameInputs.Camera camera = new FrameInputs.Camera(null, null, null, null, 0, 0, 0, 0,
                    new float[] {0, 64, 0}, new float[] {0, 1, 0}, new float[] {1, 0, 0}, new float[] {0, 0, -1},
                    0.05F, 1024, (float) Math.toRadians(70), (float) WIDTH / HEIGHT, reset);
            return new FrameInputs(camera, view(depth, depth.image), view(motion, motion.image),
                    view(before, before.image), 16);
        }

        private static FrameInputs.Image view(GpuImage image, long handle) {
            return new FrameInputs.Image(handle, image.view, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, image.format,
                    image.width, image.height, 0);
        }

        private void draw(Run run, int frame) {
            ByteBuffer bytes = upload.mapped;
            int world = 4 * WIDTH * HEIGHT;
            for (int y = 0; y < HEIGHT; y++) {
                for (int x = 0; x < WIDTH; x++) {
                    int colour = world(frame, x, y);
                    int at = 4 * (y * WIDTH + x);
                    put(bytes, at, run.bar() && bar(x, y) ? 0xffffff : colour, true);
                    put(bytes, world + at, colour, false);
                }
            }
            for (int y = 0; y < RENDER_HEIGHT; y++) {
                for (int x = 0; x < RENDER_WIDTH; x++) {
                    int at = 4 * (y * RENDER_WIDTH + x);
                    double left = 200 + STEP_X * frame;
                    double top = 160 + STEP_Y * frame;
                    boolean square = SCALE * x >= left && SCALE * x < left + SQUARE && SCALE * y >= top
                            && SCALE * y < top + SQUARE;
                    // 4 and 40 blocks away
                    bytes.putFloat(2 * world + at, square ? 0.9875F : 0.9988F);
                    int motions = 2 * world + 4 * RENDER_WIDTH * RENDER_HEIGHT;
                    bytes.putShort(motions + at, Float.floatToFloat16(square ? -run.motionX() * STEP_X / 2F : 0));
                    bytes.putShort(motions + at + 2, Float.floatToFloat16(square ? -run.motionY() * STEP_Y / 2F : 0));
                }
            }
        }

        private static void put(ByteBuffer bytes, int at, int colour, boolean blueFirst) {
            bytes.put(at, (byte) (blueFirst ? colour : colour >> 16)).put(at + 1, (byte) (colour >> 8))
                    .put(at + 2, (byte) (blueFirst ? colour >> 16 : colour)).put(at + 3, (byte) 255);
        }

        private void uploads(MemoryStack stack, VkCommandBuffer command) {
            long offset = 0;
            for (GpuImage image : new GpuImage[] {shown, before, depth, motion}) {
                image.transition(stack, command, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
                vkCmdCopyBufferToImage(command, upload.buffer, image.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        image.region(stack).bufferOffset(offset));
                image.transition(stack, command, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                offset += 4L * image.width * image.height;
            }
        }

        @Override
        public void close() {
            for (GpuImage image : new GpuImage[] {shown, before, depth, motion, output}) image.close();
            upload.close();
            readback.close();
            device.close();
        }
    }

    /** The mean difference from the frame halfway between the last two, over the square's way, from 0 to 255. */
    private static double error(byte[] made, boolean bar) {
        double sum = 0;
        int count = 0;
        double left = 200 + STEP_X * (FRAMES - 1.5);
        double top = 160 + STEP_Y * (FRAMES - 1.5);
        for (int y = (int) top - 20; y < top + SQUARE + 20; y++) {
            for (int x = (int) left - 30; x < left + SQUARE + 30; x++) {
                int expected = bar && bar(x, y) ? 0xffffff : world(FRAMES - 1.5, x, y);
                int at = 4 * (y * WIDTH + x);
                sum += Math.abs((expected & 255) - (made[at] & 255))
                        + Math.abs((expected >> 8 & 255) - (made[at + 1] & 255))
                        + Math.abs((expected >> 16 & 255) - (made[at + 2] & 255));
                count += 3;
            }
        }
        return sum / count;
    }

    /** Motion goes as it does to the upscaler: from a pixel to where it was, in render pixels, down being up in y. */
    @Test
    void theFrameBetweenShowsTheWorldHalfway() {
        try (Stage stage = new Stage("fsr-frames")) {
            double right = error(stage.play(new Run(1, 1, false, true)), false);
            double mirrored = error(stage.play(new Run(-1, 1, false, true)), false);
            double flipped = error(stage.play(new Run(1, -1, false, true)), false);
            System.out.printf("[chimera] AMD frame error motion=%.2f x-turned=%.2f y-turned=%.2f%n", right, mirrored,
                    flipped);
            assertTrue(right < 12, "the square isn't halfway: " + right);
            assertTrue(mirrored > 1.5 * right, "x turned over is no worse: " + mirrored + " and " + right);
            assertTrue(flipped > 1.2 * right, "y turned over is no worse: " + flipped + " and " + right);
        }
    }

    /** With the frame before the interface AMD leaves a still bar still where the world moves under it. */
    @Test
    void theInterfaceStaysPut() {
        try (Stage stage = new Stage("fsr-frames-interface")) {
            double told = barError(stage.play(new Run(1, 1, true, true)));
            double untold = barError(stage.play(new Run(1, 1, true, false)));
            System.out.printf("[chimera] AMD interface error with the frame before it=%.2f without=%.2f%n", told,
                    untold);
            assertTrue(told < untold, "the frame before the interface changes nothing: " + told + " and " + untold);
        }
    }

    private static double barError(byte[] made) {
        double sum = 0;
        int count = 0;
        for (int y = 330; y < 350; y++) {
            for (int x = 460; x < 760; x++) {
                if (!bar(x, y)) continue;
                sum += 255 - (made[4 * (y * WIDTH + x) + 1] & 255);
                count++;
            }
        }
        return sum / count;
    }
}
