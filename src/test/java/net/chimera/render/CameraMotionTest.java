// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.render.shader.GlslCompiler;
import net.chimera.render.shader.PackUniformProvider;
import net.chimera.shaderpack.ComputeValueBlock;
import net.chimera.testing.GpuCompute;
import net.chimera.testing.GpuImage;
import net.chimera.testing.HeadlessVulkan;
import net.chimera.testing.HostBuffer;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.joml.Vector4d;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.*;

/** The camera motion kernel on a GPU, against the same formula in doubles, and the signs DLSS reads. */
final class CameraMotionTest {
    private static final int WIDTH = 40;
    private static final int HEIGHT = 24;
    /** The top rows, in GL row order, hold sky. */
    private static final int SKY_ROWS = 4;
    /** The bottom-left corner holds the pack hand. */
    private static final int HAND_SIZE = 6;
    /** The world's far plane and the LODs' planes. */
    private static final double FAR = 512;
    private static final double LOD_NEAR = 24;
    private static final double LOD_FAR = 6000;

    /** A camera as the frame state serves it: matrices and a position in the world. */
    private record Camera(Matrix4d projection, Matrix4d modelView, double x, double y, double z) {
        static Camera of(double fovDegrees, double yawDegrees, double pitchDegrees, double x, double y, double z) {
            Matrix4d projection = perspective(fovDegrees, 0.05, FAR);
            Matrix4d modelView = new Matrix4d().rotateX(Math.toRadians(pitchDegrees))
                    .rotateY(Math.toRadians(yawDegrees));
            // the GPU reads float matrices, so the reference starts from the same values
            return new Camera(new Matrix4d(new Matrix4f(projection)), new Matrix4d(new Matrix4f(modelView)), x, y,
                    z);
        }

        /** Where a point of the world shows, in pixels, and its window depth. */
        Vector3d shown(Vector3d point) {
            Vector4d clip = new Vector4d(point.x - x, point.y - y, point.z - z, 1).mul(modelView).mul(projection);
            return new Vector3d((clip.x / clip.w * 0.5 + 0.5) * WIDTH, (clip.y / clip.w * 0.5 + 0.5) * HEIGHT,
                    clip.z / clip.w * 0.5 + 0.5);
        }

        /** The point {@code ahead} blocks in front of the camera's plane that shows at a texel's centre. */
        Vector3d point(int column, int row, double ahead) {
            Vector4d view = new Vector4d(((column + 0.5) / WIDTH * 2 - 1) / projection.m00() * ahead,
                    ((row + 0.5) / HEIGHT * 2 - 1) / projection.m11() * ahead, -ahead, 1)
                    .mul(new Matrix4d(modelView).invert());
            return new Vector3d(view.x + x, view.y + y, view.z + z);
        }
    }

    private static Matrix4d perspective(double fovDegrees, double near, double far) {
        return new Matrix4d().perspective(Math.toRadians(fovDegrees), WIDTH / (double) HEIGHT, near, far);
    }

    /** What each name serves is CameraHistoryUniformTest's; here, that the kernel asks for served names. */
    @Test
    void everyValueIsServed() {
        for (ComputeValueBlock.Value value : CameraMotion.LOD_VALUES) {
            assertNotNull(PackUniformProvider.resolveUniform(value.name(), value.type()), value.name());
        }
    }

    @Test
    void theKernelsCompile() {
        for (String source : List.of(CameraMotion.SOURCE, CameraMotion.LOD_SOURCE)) {
            MemoryUtil.memFree(GlslCompiler.compile("chimera_camera_motion.csh", source,
                    Shaderc.shaderc_glsl_compute_shader, GlslCompiler.Settings.PLAIN));
        }
    }

    @Test
    void motionMatchesTheFormulaAndPointsBack() {
        HeadlessVulkan.assumeEnabled();
        Camera start = Camera.of(70, 30, -10, 1_000_000.95, 64.25, -2_000_000.1);
        float[] depth = depths(start.projection());
        try (Gpu gpu = new Gpu()) {
            // turning, a wider view, and a step over a block edge far from the origin
            Camera moved = Camera.of(72, 35, -9.5, 1_000_001.25, 64.37, -2_000_000.35);
            int[] counts = compare(gpu.run(depth, moved, start), depth, moved, start);
            assertTrue(counts[0] > WIDTH * HEIGHT / 2, "most texels move: " + counts[0]);

            // a sharp turn: some points were behind last frame's camera, some fly off screen
            Camera turned = Camera.of(70, 150, -10, 1_000_000.95, 64.25, -2_000_000.1);
            counts = compare(gpu.run(depth, turned, start), depth, turned, start);
            assertTrue(counts[1] > 0, "some points were behind last frame's camera");
            assertTrue(counts[2] > 0, "some points are held at the screen's reach");

            float[] still = gpu.run(depth, start, start);
            for (float value : still) assertEquals(0.0F, value, 1e-3F, "a still camera moves nothing");

            // stepping right and up: what the centre shows now sat right of and above it last frame
            Camera level = Camera.of(70, 0, 0, 10.5, 70.0, 10.5);
            Camera stepped = Camera.of(70, 0, 0, 12.5, 72.0, 10.5);
            float[] step = gpu.run(depths(level.projection()), stepped, level);
            int centre = (HEIGHT / 2 * WIDTH + WIDTH / 2) * 2;
            assertTrue(step[centre] > 0.1F, "x points to last frame's position: " + step[centre]);
            assertTrue(step[centre + 1] > 0.1F, "y counts GL rows up: " + step[centre + 1]);
            int sky = ((HEIGHT - 1) * WIDTH + WIDTH / 2) * 2;
            assertEquals(0.0F, step[sky], 1e-3F, "the sky ignores a step");
            assertEquals(0.0F, step[sky + 1], 1e-3F, "the sky ignores a step");
            assertEquals(0.0F, step[0], 0.0F, "the hand moves with the camera");
            assertEquals(0.0F, step[1], 0.0F, "the hand moves with the camera");
        }
    }

    /** A thing's own motion stands where its tag is the pixel's depth; elsewhere, and on the hand, the camera's. */
    @Test
    void objectMotionStandsWhereItsDepthIsThePixels() {
        HeadlessVulkan.assumeEnabled();
        Camera start = Camera.of(70, 30, -10, 10.5, 64.25, -20.1);
        Camera moved = Camera.of(72, 35, -9.5, 11.25, 64.37, -20.35);
        float[] depth = depths(start.projection());
        int owned = 10 * WIDTH + 20;
        // a nearer surface drew over the thing here, so the depth is no longer the tag
        int covered = 12 * WIDTH + 25;
        int hand = 2 * WIDTH + 2;
        int[] object = new int[WIDTH * HEIGHT * 2];
        for (int texel : new int[] {owned, covered, hand}) object[texel * 2] = packHalf(3.5F, -2.25F);
        object[owned * 2 + 1] = Float.floatToRawIntBits(depth[owned]);
        object[covered * 2 + 1] = Float.floatToRawIntBits(Math.nextUp(depth[covered]));
        object[hand * 2 + 1] = Float.floatToRawIntBits(depth[hand]);
        try (Gpu gpu = new Gpu()) {
            float[] camera = gpu.run(depth, moved, start);
            float[] with = gpu.run(depth, object, moved, start);
            for (int texel = 0; texel < WIDTH * HEIGHT; texel++) {
                if (texel == owned) {
                    assertEquals(3.5F, with[texel * 2], "the thing's own x");
                    assertEquals(-2.25F, with[texel * 2 + 1], "the thing's own y");
                } else {
                    assertEquals(camera[texel * 2], with[texel * 2], "the camera's x at " + texel);
                    assertEquals(camera[texel * 2 + 1], with[texel * 2 + 1], "the camera's y at " + texel);
                }
            }
            assertEquals(0.0F, with[hand * 2], "the hand moves with the camera");
        }
    }

    /**
     * LODs at known places, half of them past the world's far plane, as the camera walks, turns and zooms: their
     * motion is where they were, and their depth is the world's own for that place, short of the sky's. The world, its
     * hand and what moves in it stay as without LODs, and hide those behind them.
     */
    @Test
    void lodsMoveAndLieWhereTheyAre() {
        HeadlessVulkan.assumeEnabled();
        Camera start = Camera.of(70, 30, -10, 1_000_000.95, 96.25, -2_000_000.1);
        Camera moved = Camera.of(72, 31, -9.5, 1_000_002.25, 97.37, -2_000_001.35);
        float[] world = depths(moved.projection());
        float[] lods = new float[WIDTH * HEIGHT];
        Vector3d[] places = new Vector3d[WIDTH * HEIGHT];
        Matrix4d lodProjection = perspective(72, LOD_NEAR, LOD_FAR);
        for (int texel = 0; texel < lods.length; texel++) {
            int column = texel % WIDTH;
            int row = texel / WIDTH;
            // an empty right half, and LODs behind the left one too
            if (column >= WIDTH / 2) world[texel] = 1;
            double ahead = 60 + 0.006 * texel * texel;
            places[texel] = row >= HEIGHT - 2 ? null : moved.point(column, row, ahead);
            Vector4d clip = new Vector4d(0, 0, -ahead, 1).mul(lodProjection);
            lods[texel] = places[texel] == null ? 1 : (float) (clip.z / clip.w * 0.5 + 0.5);
        }
        int[] object = new int[WIDTH * HEIGHT * 2];
        int owned = 10 * WIDTH + 12;
        object[owned * 2] = packHalf(3.5F, -2.25F);
        object[owned * 2 + 1] = Float.floatToRawIntBits(world[owned]);
        try (Gpu gpu = new Gpu(); Gpu lodGpu = new Gpu(true)) {
            float[] without = gpu.run(world, object, moved, start);
            float[] motion = lodGpu.run(world, lods, object, moved, start);
            float[] joined = lodGpu.joinedDepth();
            int near = 0;
            int past = 0;
            for (int texel = 0; texel < lods.length; texel++) {
                String at = "texel " + texel % WIDTH + "," + texel / WIDTH;
                if (world[texel] < 1 || places[texel] == null) {
                    assertEquals(world[texel], joined[texel], 0, at);
                    assertEquals(without[texel * 2], motion[texel * 2], 0.01F, at);
                    assertEquals(without[texel * 2 + 1], motion[texel * 2 + 1], 0.01F, at);
                    continue;
                }
                Vector3d now = moved.shown(places[texel]);
                Vector3d before = start.shown(places[texel]);
                assertEquals(before.x - now.x, motion[texel * 2], 0.02, at);
                assertEquals(before.y - now.y, motion[texel * 2 + 1], 0.02, at);
                assertTrue(joined[texel] < 1, at + " is no sky");
                assertEquals(Math.min(now.z, 1), joined[texel], 3e-7, at);
                if (now.z < 1) near++; else past++;
            }
            assertTrue(near > 50 && past > 50, near + " LODs before the world's far plane, " + past + " past it");
        }
    }

    /** GLSL's packHalf2x16: x in the low half. */
    private static int packHalf(float x, float y) {
        return (Float.floatToFloat16(y) & 0xFFFF) << 16 | (Float.floatToFloat16(x) & 0xFFFF);
    }

    /** Depths from 2 to 61 blocks ahead, with sky along the top and the pack hand in the bottom-left corner. */
    private static float[] depths(Matrix4d projection) {
        float[] depth = new float[WIDTH * HEIGHT];
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                Vector4d clip = new Vector4d(0, 0, -(2 + (x * 7 + y * 3) % 60), 1).mul(projection);
                float value = (float) (clip.z / clip.w * 0.5 + 0.5);
                if (y >= HEIGHT - SKY_ROWS) value = 1.0F;
                if (x < HAND_SIZE && y < HAND_SIZE) value = 0.5F;
                depth[y * WIDTH + x] = value;
            }
        }
        return depth;
    }

    /**
     * Checks each texel of {@code motion} against the formula; returns how many move by more than half a pixel,
     * were behind last frame's camera, and are held at twice the image's size.
     */
    private static int[] compare(float[] motion, float[] depth, Camera current, Camera previous) {
        int[] counts = new int[3];
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                double[] expected = expected(x, y, depth[y * WIDTH + x], current, previous);
                for (int axis = 0; axis < 2; axis++) {
                    float actual = motion[(y * WIDTH + x) * 2 + axis];
                    assertEquals(expected[axis], actual, 0.02 + 0.002 * Math.abs(expected[axis]),
                            "texel " + x + "," + y + " axis " + axis);
                }
                if (Math.abs(expected[0]) > 0.5) counts[0]++;
                if (expected[2] > 0) {
                    counts[1]++;
                } else if (Math.abs(expected[0]) == 2 * WIDTH || Math.abs(expected[1]) == 2 * HEIGHT) {
                    counts[2]++;
                }
            }
        }
        return counts;
    }

    /** The kernel's formula in doubles: x and y, then 1 where the point was behind last frame's camera. */
    private static double[] expected(int x, int y, float depth, Camera current, Camera previous) {
        if (depth < CameraMotion.HAND_DEPTH) return new double[3];
        double u = (x + 0.5) / WIDTH;
        double v = (y + 0.5) / HEIGHT;
        Vector4d view = new Vector4d(u * 2 - 1, v * 2 - 1, depth * 2.0 - 1, 1)
                .mul(new Matrix4d(current.projection()).invert());
        Vector4d player = new Vector4d(view.x / view.w, view.y / view.w, view.z / view.w, 1)
                .mul(new Matrix4d(current.modelView()).invert());
        if (depth < 1.0F) {
            player.add(current.x() - previous.x(), current.y() - previous.y(), current.z() - previous.z(), 0);
        }
        Vector4d clip = player.mul(previous.modelView()).mul(previous.projection());
        if (clip.w <= 0) return new double[] {2 * WIDTH, 2 * HEIGHT, 1};
        return new double[] {held((clip.x / clip.w * 0.5 + 0.5 - u) * WIDTH, 2 * WIDTH),
                held((clip.y / clip.w * 0.5 + 0.5 - v) * HEIGHT, 2 * HEIGHT), 0};
    }

    private static double held(double value, double reach) {
        return Math.max(-reach, Math.min(reach, value));
    }

    /** Either kernel with its depth, motion and value block, on a headless device. */
    private static final class Gpu implements AutoCloseable {
        private final HeadlessVulkan.Device gpu = new HeadlessVulkan.Device("Chimera camera motion test",
                VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT);
        /** A depth-stencil image read through a depth view, as in game. */
        private final GpuImage depth = new GpuImage(gpu, VK_FORMAT_D32_SFLOAT_S8_UINT, WIDTH, HEIGHT,
                VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT,
                VK_IMAGE_ASPECT_DEPTH_BIT | VK_IMAGE_ASPECT_STENCIL_BIT, VK_IMAGE_ASPECT_DEPTH_BIT);
        private final GpuImage motion = new GpuImage(gpu, VK_FORMAT_R16G16_SFLOAT, WIDTH, HEIGHT,
                VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT, VK_IMAGE_ASPECT_COLOR_BIT,
                VK_IMAGE_ASPECT_COLOR_BIT);
        private final GpuImage object = new GpuImage(gpu, VK_FORMAT_R32G32_UINT, WIDTH, HEIGHT,
                VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT, VK_IMAGE_ASPECT_COLOR_BIT,
                VK_IMAGE_ASPECT_COLOR_BIT);
        private final HostBuffer upload = new HostBuffer(gpu, WIDTH * HEIGHT * 4L, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        private final HostBuffer objectUpload = new HostBuffer(gpu, WIDTH * HEIGHT * 8L,
                VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        private final HostBuffer readback = new HostBuffer(gpu, WIDTH * HEIGHT * 4L,
                VK_BUFFER_USAGE_TRANSFER_DST_BIT);
        private final GpuImage lodDepth = new GpuImage(gpu, VK_FORMAT_D32_SFLOAT, WIDTH, HEIGHT,
                VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT, VK_IMAGE_ASPECT_DEPTH_BIT,
                VK_IMAGE_ASPECT_DEPTH_BIT);
        private final GpuImage joined = new GpuImage(gpu, VK_FORMAT_R32_SFLOAT, WIDTH, HEIGHT,
                VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT, VK_IMAGE_ASPECT_COLOR_BIT,
                VK_IMAGE_ASPECT_COLOR_BIT);
        private final HostBuffer lodUpload = new HostBuffer(gpu, WIDTH * HEIGHT * 4L,
                VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        private final HostBuffer joinedReadback = new HostBuffer(gpu, WIDTH * HEIGHT * 4L,
                VK_BUFFER_USAGE_TRANSFER_DST_BIT);
        private final HostBuffer values = new HostBuffer(gpu, ComputeValueBlock.bufferSize(CameraMotion.LOD_VALUES),
                VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
        private final boolean lods;
        private final GpuCompute kernel;

        Gpu() {
            this(false);
        }

        Gpu(boolean lods) {
            this.lods = lods;
            ByteBuffer code = GlslCompiler.compile("chimera_camera_motion.csh",
                    lods ? CameraMotion.LOD_SOURCE : CameraMotion.SOURCE, Shaderc.shaderc_glsl_compute_shader,
                    GlslCompiler.Settings.PLAIN);
            List<Integer> types = new ArrayList<>(List.of(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                    VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER));
            if (lods) {
                types.addAll(List.of(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE));
            }
            types.add(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER);
            try {
                kernel = new GpuCompute(gpu, code, types.stream().mapToInt(type -> type).toArray());
            } finally {
                MemoryUtil.memFree(code);
            }
            kernel.writeImage(0, depth, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            kernel.writeImage(1, motion, VK_IMAGE_LAYOUT_GENERAL);
            kernel.writeImage(2, object, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            if (lods) {
                kernel.writeImage(3, lodDepth, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                kernel.writeImage(4, joined, VK_IMAGE_LAYOUT_GENERAL);
            }
            kernel.writeBuffer(types.size() - 1, values);
        }

        /** The motion for {@code depthValues} as {@code current} sees what {@code previous} saw, x and y per texel. */
        float[] run(float[] depthValues, Camera current, Camera previous) {
            return run(depthValues, new int[WIDTH * HEIGHT * 2], current, previous);
        }

        /** As run, with things' own motion and depth tags, two words per texel, where they wrote any. */
        float[] run(float[] depthValues, int[] objectValues, Camera current, Camera previous) {
            return run(depthValues, new float[WIDTH * HEIGHT], objectValues, current, previous);
        }

        /** As run, with the LODs' depth. */
        float[] run(float[] depthValues, float[] lodValues, int[] objectValues, Camera current, Camera previous) {
            for (int index = 0; index < depthValues.length; index++) {
                upload.mapped.putFloat(index * 4, depthValues[index]);
                lodUpload.mapped.putFloat(index * 4, lodValues[index]);
            }
            for (int index = 0; index < objectValues.length; index++) {
                objectUpload.mapped.putInt(index * 4, objectValues[index]);
            }
            writeValues(current, previous);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkCommandBuffer command = gpu.begin();
                upload(stack, command, upload, depth);
                upload(stack, command, lodUpload, lodDepth);
                upload(stack, command, objectUpload, object);
                motion.transition(stack, command, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL);
                joined.transition(stack, command, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL);
                kernel.dispatch(command, ComputeKernel.imageGroups(WIDTH), ComputeKernel.imageGroups(HEIGHT));
                download(stack, command, motion, readback);
                if (lods) download(stack, command, joined, joinedReadback);
                HostBuffer.hostReads(stack, command);
                gpu.submitAndWait(stack);
            }
            float[] result = new float[WIDTH * HEIGHT * 2];
            for (int index = 0; index < result.length; index++) {
                result[index] = Float.float16ToFloat(readback.mapped.getShort(index * 2));
            }
            return result;
        }

        /** The last run's. */
        float[] joinedDepth() {
            float[] depths = new float[WIDTH * HEIGHT];
            joinedReadback.mapped.asFloatBuffer().get(depths);
            return depths;
        }

        private static void upload(MemoryStack stack, VkCommandBuffer command, HostBuffer from, GpuImage to) {
            to.transition(stack, command, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            vkCmdCopyBufferToImage(command, from.buffer, to.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    to.region(stack));
            to.transition(stack, command, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        }

        private static void download(MemoryStack stack, VkCommandBuffer command, GpuImage from, HostBuffer to) {
            from.transition(stack, command, VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            vkCmdCopyImageToBuffer(command, from.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, to.buffer,
                    from.region(stack));
        }

        private void writeValues(Camera current, Camera previous) {
            ByteBuffer block = values.mapped;
            for (ComputeValueBlock.Value value : lods ? CameraMotion.LOD_VALUES : CameraMotion.VALUES) {
                int at = value.offset();
                switch (value.name()) {
                    case "gbufferProjectionInverse" ->
                            new Matrix4f(new Matrix4d(current.projection()).invert()).get(at, block);
                    case "gbufferProjection" -> new Matrix4f(current.projection()).get(at, block);
                    // the camera's own angle and shape between other planes
                    case "dhProjectionInverse" -> new Matrix4f().setPerspective(
                            (float) current.projection().perspectiveFov(), WIDTH / (float) HEIGHT, (float) LOD_NEAR,
                            (float) LOD_FAR).invert().get(at, block);
                    case "gbufferModelViewInverse" ->
                            new Matrix4f(new Matrix4d(current.modelView()).invert()).get(at, block);
                    case "gbufferPreviousModelView" -> new Matrix4f(previous.modelView()).get(at, block);
                    case "gbufferPreviousProjection" -> new Matrix4f(previous.projection()).get(at, block);
                    case "cameraPositionInt" -> putInts(block, at, current);
                    case "cameraPositionFract" -> putFractions(block, at, current);
                    case "previousCameraPositionInt" -> putInts(block, at, previous);
                    case "previousCameraPositionFract" -> putFractions(block, at, previous);
                    default -> throw new AssertionError("unfilled value " + value.name());
                }
            }
        }

        private static void putInts(ByteBuffer block, int at, Camera camera) {
            double[] position = {camera.x(), camera.y(), camera.z()};
            for (int axis = 0; axis < 3; axis++) block.putInt(at + axis * 4, (int) Math.floor(position[axis]));
        }

        private static void putFractions(ByteBuffer block, int at, Camera camera) {
            double[] position = {camera.x(), camera.y(), camera.z()};
            for (int axis = 0; axis < 3; axis++) {
                block.putFloat(at + axis * 4, (float) (position[axis] - Math.floor(position[axis])));
            }
        }

        @Override
        public void close() {
            kernel.close();
            values.close();
            joinedReadback.close();
            lodUpload.close();
            joined.close();
            lodDepth.close();
            readback.close();
            objectUpload.close();
            upload.close();
            object.close();
            motion.close();
            depth.close();
            gpu.close();
        }
    }
}
