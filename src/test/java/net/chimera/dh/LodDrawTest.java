// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import com.seibel.distanthorizons.api.enums.rendering.EDhApiBlockMaterial;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiFogFalloff;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiHeightFogDirection;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiHeightFogMixMode;
import com.seibel.distanthorizons.api.interfaces.config.IDhApiConfigValue;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiFogRenderParam;
import com.seibel.distanthorizons.api.objects.math.DhApiVec3d;
import com.seibel.distanthorizons.api.objects.render.DhApiRenderableBox;
import com.seibel.distanthorizons.core.enums.EDhDirection;
import net.chimera.render.shader.GlslCompiler;
import net.chimera.testing.GpuDraw;
import net.chimera.testing.GpuImage;
import net.chimera.testing.HeadlessVulkan;
import net.chimera.testing.HostBuffer;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.awt.Color;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.*;

/** LODs drawn with the shaders the game uses without a pack, into an image that the test looks at. */
final class LodDrawTest {
    private static final int SIZE = 128;
    /** What lies behind everything, as the sky does. */
    private static final Vector3f SKY = new Vector3f(1, 0, 1);
    /** How bright the light map is below full sky light. */
    private static final float DIM = 0.5F;

    /** For every picture: a driver has crashed while many devices came and went. */
    private static HeadlessVulkan.Device gpu;

    @BeforeEach
    void openDevice() {
        HeadlessVulkan.assumeEnabled();
        if (gpu == null) gpu = new HeadlessVulkan.Device("chimera-lod-draw", VK_QUEUE_GRAPHICS_BIT);
    }

    @AfterAll
    static void closeDevice() {
        if (gpu != null) gpu.close();
        gpu = null;
    }

    @SuppressWarnings("unchecked")
    private static <T> IDhApiConfigValue<T> set(T value) {
        return (IDhApiConfigValue<T>) Proxy.newProxyInstance(LodDrawTest.class.getClassLoader(),
                new Class<?>[]{IDhApiConfigValue.class}, (proxy, method, arguments) -> value);
    }

    /** No noise, a flat world, and LODs from {@code nearPlane} and Distant Horizons' margin on. */
    static LodSettings settings(int curvature, boolean lodsOnly) {
        return new LodSettings(set(true), set(64), set(true), set(true), set(curvature), set(lodsOnly), set(false),
                set(4), set(0.05F), set(1024));
    }

    private static Matrix4f projection(float near, float far) {
        // upright, reversed: what LodFrameValues.clip makes of the game's
        float depth = near / (far - near);
        Matrix4f projection = new Matrix4f().setPerspective((float) Math.toRadians(70), 1, near, far, true);
        return projection.m22(depth).m32(depth * far);
    }

    static DhApiFogRenderParam fog(Color colour, float start, float end) {
        return new DhApiFogRenderParam(colour, EDhApiFogFalloff.LINEAR, start, end, 0, 1, 1, EDhApiFogFalloff.LINEAR,
                EDhApiHeightFogMixMode.SPHERICAL, EDhApiHeightFogDirection.ABOVE_CAMERA, 0, 0, 1, 0, 1, 1);
    }

    /** One picture: draws added in order, then read back. */
    private static final class Scene implements AutoCloseable {
        private final GpuDraw target = new GpuDraw(gpu, SIZE, SIZE);
        private final List<AutoCloseable> memory = new ArrayList<>();
        private final HostBuffer values = host(LodFrameValues.BYTES, VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
        private final HostBuffer indices = host(LodDraws.INDEXED_QUADS * 6 * 4, VK_BUFFER_USAGE_INDEX_BUFFER_BIT);
        private final HostBuffer nothing = host(16, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
        private final HostBuffer read = host(SIZE * SIZE * 4, VK_BUFFER_USAGE_TRANSFER_DST_BIT);
        private final GpuImage light;
        private final GpuImage atlas;
        private final List<Runnable> draws = new ArrayList<>();
        private MemoryStack stack;
        private VkCommandBuffer command;

        /** @param tile the texels of tile 1 */
        Scene(int[] tile) {
            int[] lights = new int[256];
            for (int i = 0; i < 256; i++) {
                int grey = Math.round(255 * (i / 16 == 15 ? 1 : DIM));
                lights[i] = 0xFF000000 | grey << 16 | grey << 8 | grey;
            }
            light = texture(16, 16, lights);
            int[] tiles = new int[4096 * 16];
            for (int i = 0; tile != null && i < 256; i++) tiles[i / 16 * 4096 + 16 + i % 16] = tile[i];
            atlas = texture(4096, 16, tiles);
            for (int quad = 0; quad < LodDraws.INDEXED_QUADS; quad++) {
                int[] corners = {0, 1, 2, 2, 3, 0};
                for (int i = 0; i < 6; i++) indices.mapped.putInt((quad * 6 + i) * 4, quad * 4 + corners[i]);
            }
            target.depthTest(VK_COMPARE_OP_GREATER, true);
        }

        private HostBuffer host(int bytes, int usage) {
            HostBuffer buffer = new HostBuffer(gpu, bytes, usage);
            memory.add(buffer);
            return buffer;
        }

        private GpuImage texture(int width, int height, int[] texels) {
            GpuImage image = new GpuImage(gpu, VK_FORMAT_R8G8B8A8_UNORM, width, height,
                    VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT, VK_IMAGE_ASPECT_COLOR_BIT,
                    VK_IMAGE_ASPECT_COLOR_BIT);
            memory.add(image);
            HostBuffer staging = host(texels.length * 4, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
            staging.mapped.asIntBuffer().put(texels);
            try (MemoryStack frame = MemoryStack.stackPush()) {
                VkCommandBuffer commands = gpu.begin();
                image.transition(frame, commands, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
                vkCmdCopyBufferToImage(commands, staging.buffer, image.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        image.region(frame));
                image.transition(frame, commands, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                gpu.submitAndWait(frame);
            }
            return image;
        }

        Scene view(Matrix4f clip, float cameraHeight, float nearPlane, LodSettings settings, DhApiFogRenderParam fog) {
            // whichever way the view is turned
            float farPlane = clip.m32() / new Vector3f(clip.m02(), clip.m12(), clip.m22()).length();
            LodFrameValues.write(MemoryUtil.memAddress(values.mapped), new LodFrameValues.View(clip, clip, cameraHeight,
                    nearPlane, farPlane, 1024, 320), settings, fog);
            return this;
        }

        Scene lods(byte[] quads, boolean blend, float... origin) {
            return add("lods", quads, null, blend, 1, origin);
        }

        /** Only what a frame with this view draws of them. */
        Scene picked(byte[] quads, Matrix4f clip, float cut, boolean blend, float... origin) {
            return add("lods", quads, LodFrameTest.runs(quads, clip, cut, origin), blend, 1, origin);
        }

        Scene boxes(ByteBuffer boxes, float... group) {
            byte[] bytes = new byte[boxes.remaining()];
            boxes.get(bytes);
            return add("boxes", bytes, null, true, 6, group);
        }

        /** @param runs first records and counts, or null for all */
        private Scene add(String shader, byte[] records, List<int[]> runs, boolean blend, int quadsEach,
                          float... origins) {
            int storage = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;
            // something before them, so that a draw has to find its own
            int skipped = 7;
            HostBuffer quads = host((skipped * 32) + records.length, storage);
            quads.mapped.put(skipped * 32, records);
            int[] table = Quads.models();
            HostBuffer models = host(table.length * 4, storage);
            models.mapped.asIntBuffer().put(table);
            HostBuffer places = host(16 + (origins.length + 3) / 4 * 16, storage);
            places.mapped.asFloatBuffer().put(4, origins);
            ByteBuffer vertex = compile(shader + ".vsh", Shaderc.shaderc_glsl_vertex_shader);
            ByteBuffer fragment = compile(shader + ".fsh", Shaderc.shaderc_glsl_fragment_shader);
            GpuDraw.Pipeline pipeline = target.pipeline(vertex, fragment, 0, new int[0], new int[0], blend,
                    VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
                    VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
                    VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
            MemoryUtil.memFree(vertex);
            MemoryUtil.memFree(fragment);
            pipeline.descriptors.writeBuffer(0, values);
            pipeline.descriptors.writeBuffer(1, quads);
            pipeline.descriptors.writeBuffer(2, models);
            pipeline.descriptors.writeBuffer(3, places);
            pipeline.descriptors.writeImage(4, light, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            pipeline.descriptors.writeImage(5, atlas, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            for (int[] run : runs == null ? List.of(new int[]{0, records.length / 32}) : runs) {
                draws.add(() -> pipeline.draw(stack, command, nothing, indices, run[1] * quadsEach * 6, 1, 0,
                        (skipped + run[0]) * quadsEach * 4, 1));
            }
            return this;
        }

        private static ByteBuffer compile(String name, int kind) {
            return GlslCompiler.compile(name, LodShaders.source(name), kind, GlslCompiler.Settings.OPTIMIZED);
        }

        /** The picture, top row first. */
        Vector3f[][] draw() {
            try (MemoryStack frame = MemoryStack.stackPush()) {
                stack = frame;
                command = gpu.begin();
                target.begin(frame, command, SKY.x, SKY.y, SKY.z, 0);
                draws.forEach(Runnable::run);
                target.end(command);
                vkCmdCopyImageToBuffer(command, target.colour.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, read.buffer,
                        target.colour.region(frame));
                HostBuffer.hostReads(frame, command);
                gpu.submitAndWait(frame);
            }
            Vector3f[][] picture = new Vector3f[SIZE][SIZE];
            for (int i = 0; i < SIZE * SIZE; i++) {
                int pixel = read.mapped.getInt(i * 4);
                picture[i / SIZE][i % SIZE] = new Vector3f(pixel & 255, pixel >> 8 & 255, pixel >> 16 & 255).div(255);
            }
            return picture;
        }

        @Override
        public void close() {
            target.close();
            for (AutoCloseable held : memory) {
                try {
                    held.close();
                } catch (Exception failure) {
                    throw new IllegalStateException(failure);
                }
            }
        }
    }

    /** Where the pixel's ray goes, one block ahead. */
    private static Vector3f ray(int row, int column) {
        float reach = (float) Math.tan(Math.toRadians(35));
        return new Vector3f(((column + 0.5F) / SIZE * 2 - 1) * reach, (1 - (row + 0.5F) / SIZE * 2) * reach, -1);
    }

    private static void same(Vector3f expected, Vector3f actual, String where) {
        assertTrue(expected.distance(actual) < 0.012F, where + ": expected " + expected + ", was " + actual);
    }

    /** Eight blocks a column, lit by the sky alone; every other column is a shade off, so none are merged. */
    private static byte[] ground(int colour) {
        return Quads.compact(3, builder -> {
            for (short x = 0; x < 64; x++) {
                for (short z = 0; z < 64; z++) {
                    builder.addQuadUp(x, (short) 10, z, (short) 1, colour ^ (x + z) % 2, (short) 0, (byte) 0, 0,
                            (byte) 15, (byte) 0, (short) 0);
                }
            }
        });
    }

    /** A wall across the view, facing the camera, {@code height} blocks high. */
    private static byte[] wall(int colour, int height, int sky) {
        return Quads.compact(3, builder -> builder.addQuadAdj(EDhDirection.SOUTH, (short) 0, (short) 0, (short) 0,
                (short) 64, (short) height, colour, (short) 0, (byte) 0, 0, (byte) sky, (byte) 0, (short) 0, null,
                false));
    }

    @Test
    void theGroundFadesInAndGoesUnderInFog() {
        Vector3f base = new Vector3f(0x20, 0x80, 0x40).div(255);
        Vector3f haze = new Vector3f(0.8F, 0.8F, 1);
        float nearPlane = 100;
        float cut = nearPlane + 16;
        try (Scene scene = new Scene(null)) {
            Vector3f[][] picture = scene
                    .view(projection(7.5F, 4000), 80, nearPlane, settings(0, false),
                            fog(new Color(haze.x, haze.y, haze.z), 0.1F, 0.6F))
                    .lods(ground(0xFF208040), false, -256, -60, -512).draw();
            int cutAway = 0;
            int fading = 0;
            int kept = 0;
            int halfway = 0;
            int keptHalfway = 0;
            int drawn = 0;
            for (int row = 0; row < SIZE; row++) {
                for (int column = 0; column < SIZE; column++) {
                    Vector3f ray = ray(row, column);
                    float blocks = ray.y < 0 ? 50 / -ray.y : Float.POSITIVE_INFINITY;
                    float away = ray.length() * blocks;
                    String where = row + ", " + column + ", " + away + " away";
                    Vector3f pixel = picture[row][column];
                    boolean edge = Math.abs(blocks - 512) < 12 || Math.abs(Math.abs(ray.x * blocks) - 256) < 3;
                    if (edge) continue;
                    boolean ground = blocks < 512 && Math.abs(ray.x * blocks) < 256;
                    float share = Math.clamp((away / 1024 - 0.1F) / 0.5F, 0, 1);
                    Vector3f shown = base.lerp(haze, share, new Vector3f());
                    if (!ground || away < cut - 1) {
                        same(SKY, pixel, where);
                        if (ground) cutAway++;
                    } else if (away > cut * 1.5F + 1) {
                        same(shown, pixel, where);
                        drawn++;
                    } else {
                        fading++;
                        boolean half = Math.abs(away / cut - 1.25F) < 0.05F;
                        if (half) halfway++;
                        if (SKY.distance(pixel) < 0.012F) continue;
                        same(shown, pixel, where);
                        kept++;
                        if (half) keptHalfway++;
                    }
                }
            }
            assertTrue(cutAway > 500, cutAway + " cut");
            assertTrue(drawn > 1500, drawn + " drawn");
            assertTrue(kept > fading / 4 && kept < fading * 3 / 4, kept + " of " + fading + " fading in");
            assertEquals(0.5F, (float) keptHalfway / halfway, 0.12F, keptHalfway + " of " + halfway + " halfway");
        }
    }

    /** Halfway through at 280 blocks, with the far plane at 400: solid ones pixel by pixel, others by their alpha. */
    @Test
    void lodsGiveWayToTheSkyBeforeTheFarPlane() {
        Matrix4f projection = projection(7.5F, 400);
        try (Scene scene = new Scene(null)) {
            Vector3f[][] picture = scene.view(projection, 80, 20, settings(0, false), null)
                    .lods(ground(0xFF208040), false, -256, -60, -512).draw();
            Vector3f base = new Vector3f(0x20, 0x80, 0x40).div(255);
            int halfway = 0;
            int kept = 0;
            int gone = 0;
            for (int row = SIZE / 2 + 1; row < SIZE; row++) {
                for (int column = 0; column < SIZE; column++) {
                    Vector3f ray = ray(row, column);
                    float away = ray.length() * 50 / -ray.y;
                    if (Math.abs(ray.x) * 50 / -ray.y > 250) continue;
                    boolean sky = SKY.distance(picture[row][column]) < 0.012F;
                    if (!sky) same(base, picture[row][column], away + " away");
                    if (away > 60 && away < 198) assertTrue(!sky, away + " away");
                    if (away > 361) {
                        assertTrue(sky, away + " away");
                        gone++;
                    }
                    if (Math.abs(away - 280) > 12) continue;
                    halfway++;
                    if (!sky) kept++;
                }
            }
            assertTrue(gone > 50 && halfway > 50, gone + " gone, " + halfway + " halfway");
            assertEquals(0.5F, (float) kept / halfway, 0.15F, kept + " of " + halfway);
        }
        try (Scene scene = new Scene(null)) {
            Vector3f[][] picture = scene.view(projection, 80, 20, settings(0, false), null)
                    .lods(wall(0x80FFFFFF, 400, 15), true, -256, -100, -280).draw();
            same(SKY.lerp(new Vector3f(1, 1, 1), 0.25F, new Vector3f()), picture[SIZE / 2][SIZE / 2], "water");
        }
        ByteBuffer cloud = ByteBuffer.allocateDirect(LodBoxBuffer.BOX_BYTES).order(ByteOrder.nativeOrder());
        LodBoxBuffer.put(cloud, new DhApiRenderableBox(new DhApiVec3d(), new DhApiVec3d(100, 40, 100), Color.WHITE,
                EDhApiBlockMaterial.UNKNOWN), new DhApiVec3d());
        try (Scene scene = new Scene(null)) {
            Vector3f[][] picture = scene.view(projection, 80, 20, settings(0, false), null)
                    .boxes(cloud.flip(), -50, -20, -380, 15 | 15 << 4, 1, 1, 1, 1, 1, 1, 0, 0).draw();
            same(SKY.lerp(new Vector3f(1, 1, 1), 0.5F, new Vector3f()), picture[SIZE / 2][SIZE / 2], "a cloud");
        }
    }

    @Test
    void theNearerWallHidesTheFartherWhateverTheOrder() {
        Vector3f near = new Vector3f(1, 0.5F, 0).mul(DIM);
        for (boolean nearFirst : new boolean[]{true, false}) {
            try (Scene scene = new Scene(null)) {
                scene.view(projection(7.5F, 100_000), 80, 20, settings(0, false), null);
                byte[] orange = wall(0xFFFF8000, 4000, 7);
                byte[] blue = wall(0xFF0000FF, 4000, 15);
                if (nearFirst) scene.lods(orange, false, -256, -2000, -20_000);
                scene.lods(blue, false, -256, -2000, -20_008);
                if (!nearFirst) scene.lods(orange, false, -256, -2000, -20_000);
                Vector3f[][] picture = scene.draw();
                // the walls are a few pixels wide out there
                same(near, picture[SIZE / 2][SIZE / 2], "near first " + nearFirst);
            }
        }
    }

    @Test
    void waterBlendsOverWhatIsBehindIt() {
        try (Scene scene = new Scene(null)) {
            scene.view(projection(7.5F, 4000), 80, 20, settings(0, false), null)
                    .lods(wall(0xFFFFFFFF, 400, 15), false, -256, -100, -300)
                    .lods(wall(0x40FF0000, 100, 15), true, -256, -100, -200);
            Vector3f[][] picture = scene.draw();
            same(new Vector3f(1, 1, 1), picture[SIZE / 4][SIZE / 2], "above the water");
            same(new Vector3f(1, 0.75F, 0.75F), picture[SIZE * 5 / 8][SIZE / 2], "through the water");
        }
    }

    @Test
    void facesTurnedAwayAreNotDrawn() {
        try (Scene scene = new Scene(null)) {
            // the ground from below
            Vector3f[][] picture = scene.view(projection(7.5F, 4000), 0, 20, settings(0, false), null)
                    .lods(ground(0xFF208040), false, -256, 40, -512).draw();
            for (Vector3f[] row : picture) for (Vector3f pixel : row) same(SKY, pixel, "from below");
        }
    }

    /** Not a pixel changes for what a frame leaves out, wherever the camera stands. */
    @Test
    void whatIsLeftOutWouldNotShow() {
        // among the hills, over them, under the roof's edge, and beside, above and below it all
        float[][] around = {{128, 50, 128}, {128, 90, 128}, {20, 150, 200}, {-90, 40, 128}, {300, 230, 300},
                {128, 10, 128}};
        compare(2, 0.5F, settings(0, true), around);
        // on a globe, from outside and inside, of a mile across
        compare(2, 0.5F, settings(8000, true), around);
        compare(2, 0.5F, settings(-8000, true), around);
        // where all or part of them is nearer than LODs show
        compare(0, 60, settings(0, false), new float[][]{{32, 50, 32}, {30, 90, 34}, {60, 150, 10}, {32, 0, 32},
                {-20, 60, 40}});
    }

    private static void compare(int detail, float nearPlane, LodSettings settings, float[][] cameras) {
        byte[] solid = Quads.compact(detail, Quads.hills(20, 60, 200, 255, (byte) 0));
        byte[] clear = Quads.compact(detail, Quads.hills(20, 60, 200, 90, (byte) 0));
        float cut = LodFrameValues.globe(settings) == 0 ? LodFrameValues.nearCut(nearPlane, settings) : -1;
        for (float[] camera : cameras) {
            for (float pitch : new float[]{-0.7F, 0.1F, 0.8F}) {
                Matrix4f clip = projection(0.5F, 1000).rotateX(pitch).rotateY(pitch * 4 + camera[0]);
                float[] origin = {-camera[0], -camera[1], -camera[2]};
                Vector3f[][][] pictures = new Vector3f[2][][];
                for (int picked = 0; picked < 2; picked++) {
                    try (Scene scene = new Scene(null)) {
                        scene.view(clip, camera[1], nearPlane, settings, null);
                        if (picked == 0) scene.lods(solid, false, origin).lods(clear, true, origin);
                        else scene.picked(solid, clip, cut, false, origin).picked(clear, clip, cut, true, origin);
                        pictures[picked] = scene.draw();
                    }
                }
                for (int row = 0; row < SIZE; row++) assertArrayEquals(pictures[0][row], pictures[1][row]);
            }
        }
    }

    /** Red to the right, green downwards, as a picture is seen; its clear corner is a hole in a model. */
    @Test
    void aTextureIsUprightAndTintsItsBlock() {
        int[] tile = new int[256];
        for (int i = 0; i < 256; i++) {
            int across = i % 16;
            int down = i / 16;
            tile[i] = across < 8 && down < 8 ? 0 : 0xFF000000 | 128 << 16 | (down < 8 ? 64 : 128) << 8
                    | (across < 8 ? 64 : 128);
        }
        for (boolean whole : new boolean[]{true, false}) {
            byte[] face = Quads.compact(0, builder -> builder.addQuadAdj(EDhDirection.SOUTH, (short) 0, (short) 0,
                    (short) 0, (short) 1, (short) 1, 0xFF808080, (short) 1, (byte) 0, 0, (byte) 15, (byte) 0,
                    (short) 0, null, whole));
            try (Scene scene = new Scene(tile)) {
                Vector3f[][] picture = scene.view(projection(0.1F, 100), 0, 0.1F, settings(0, true), null)
                        .lods(face, false, -0.5F, -0.5F, -1).draw();
                float half = 0x80 / 255F;
                // a quarter of a block from the centre is a third of the way to the picture's edge
                int near = SIZE / 2 - SIZE / 6;
                int far = SIZE / 2 + SIZE / 6;
                same(whole ? SKY : new Vector3f(half, half, half), picture[near][near], "top left, whole " + whole);
                same(new Vector3f(half, half / 2, half), picture[near][far], "top right");
                same(new Vector3f(half / 2, half, half), picture[far][near], "bottom left");
                same(new Vector3f(half, half, half), picture[far][far], "bottom right");
            }
        }
    }

    @Test
    void aGlobeDropsTheHorizon() {
        // 6371 blocks of radius: 400 blocks out the ground lies 12.5 lower
        int[] top = new int[2];
        for (int bent = 0; bent < 2; bent++) {
            try (Scene scene = new Scene(null)) {
                Vector3f[][] picture = scene.view(projection(7.5F, 4000), 80, 20, settings(bent * 1000, false), null)
                        .lods(ground(0xFF208040), false, -256, -60, -512).draw();
                while (picture[top[bent]][SIZE / 2].equals(SKY, 0.01F)) top[bent]++;
            }
        }
        float reach = (float) Math.tan(Math.toRadians(35));
        float flat = (1 + 50 / 512F / reach) * SIZE / 2;
        float dropped = (1 + (50 + 512 * 512 / 2F / 6371) / 512F / reach) * SIZE / 2;
        assertEquals(flat, top[0], 1.5F);
        assertEquals(dropped, top[1], 1.5F);
        assertTrue(top[1] > top[0]);
    }

    @Test
    void aCloudIsShadedByItsFaces() {
        DhApiVec3d base = new DhApiVec3d(1000, 0, 1000);
        ByteBuffer boxes = ByteBuffer.allocateDirect(LodBoxBuffer.BOX_BYTES).order(ByteOrder.nativeOrder());
        LodBoxBuffer.put(boxes, new DhApiRenderableBox(new DhApiVec3d(1000, 0, 1000), new DhApiVec3d(1100, 40, 1100),
                new Color(255, 255, 255), EDhApiBlockMaterial.UNKNOWN), base);
        try (Scene scene = new Scene(null)) {
            // where the group lies and its full light, then down, up, north, south, west and east
            Vector3f[][] picture = scene.view(projection(7.5F, 4000), 80, 20, settings(0, false), null)
                    .boxes(boxes.flip(), -50, -20, -300, 15 | 15 << 4, 0.1F, 0.2F, 0.3F, 0.4F, 0.6F, 0.7F, 0, 0)
                    .draw();
            same(new Vector3f(0.4F, 0.4F, 0.4F), picture[SIZE / 2][SIZE / 2], "the south face");
        }
        ByteBuffer again = boxes.rewind();
        try (Scene scene = new Scene(null)) {
            Vector3f[][] picture = scene.view(projection(7.5F, 4000), 80, 20, settings(0, false), null)
                    .boxes(again, -50, -140, -300, 15 | 15 << 4, 0.1F, 0.2F, 0.3F, 0.4F, 0.6F, 0.7F, 0, 0).draw();
            same(new Vector3f(0.2F, 0.2F, 0.2F), picture[SIZE * 4 / 5][SIZE / 2], "the top, from above");
        }
    }
}
