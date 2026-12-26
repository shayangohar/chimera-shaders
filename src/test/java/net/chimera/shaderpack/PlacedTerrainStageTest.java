// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import net.chimera.render.shader.GlslCompiler;
import net.chimera.testing.GpuDraw;
import net.chimera.testing.GpuImage;
import net.chimera.testing.HeadlessVulkan;
import net.chimera.testing.HostBuffer;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.lwjgl.vulkan.VK10.*;

/** A terrain program that bends the world is found out by its vertices; one that only sways plants is not. */
final class PlacedTerrainStageTest {
    private static final Pattern SAMPLER = Pattern.compile("layout\\(binding = (\\d+)\\) uniform [ui]?sampler(\\d)D");
    private static final Pattern BLOCK = Pattern.compile("layout\\(binding = (\\d+)\\) uniform \\w+ \\{([^}]*)\\}");
    private static final Pattern STORAGE = Pattern.compile("layout\\(std430, binding = (\\d+)\\)");
    private static final Pattern MEMBER = Pattern.compile("(\\w+) (\\w+);");
    private static final Map<String, int[]> TYPES = Map.of("float", new int[]{4, 4}, "int", new int[]{4, 4},
            "uint", new int[]{4, 4}, "vec2", new int[]{8, 8}, "ivec2", new int[]{8, 8}, "vec3", new int[]{16, 12},
            "ivec3", new int[]{16, 12}, "vec4", new int[]{16, 16}, "ivec4", new int[]{16, 16},
            "mat4", new int[]{16, 64});
    private static final int SIZE = 1024;
    /** A quad for every block id. */
    private static final int VERTICES = 4 << 15;
    private static final int WORDS = 8;
    private static final float[] TIMES = {0.4F, 31.7F, 977.3F};
    /** What a vertex may move, in blocks, for the least that passes. */
    private static final float[] ALLOWANCES = {0.01F, 0.05F, 0.1F, 0.2F, 0.4F, 0.8F, 1.6F};

    @Test
    void aProgramThatBendsTheWorldIsFoundOut() {
        assumeStores();
        try (HeadlessVulkan.Device gpu = device(); Bench bench = new Bench(gpu)) {
            for (String stage : InstancedTerrainStageTest.stages()) {
                // a shadow stage has no camera to compare with
                if (!stage.contains(" MVP;")) continue;
                assertEquals(0, bench.outOfPlace(stage, 0.2F), "as it stands");
                assertEquals(0, bench.outOfPlace(after(stage, "gl_Position.xy += 0.5 / 1024.0 * gl_Position.w;"), 0.2F),
                        "a pixel of jitter");
                assertEquals(0, bench.outOfPlace(after(stage, "gl_Position += MVP * vec4(0.0, 0.1, 0.0, 0.0);"), 0.2F),
                        "a swaying plant");
                String diagonal = "gl_Position += MVP * vec4(0.14, 0.14, 0.14, 0.0);";
                assertNotEquals(0, bench.outOfPlace(after(stage, diagonal), 0.2F), "within reach on each axis alone");
                String bent = "vec3 far = chimeraWorldPosition(); gl_Position -= MVP * vec4(0.0, "
                        + "dot(far.xz, far.xz) / 1024.0, 0.0, 0.0);";
                assertNotEquals(0, bench.outOfPlace(after(stage, bent), 0.2F), "a curved world");
                assertNotEquals(0, bench.outOfPlace(after(stage, "gl_Position.xy = gl_Position.xy * 0.7 - 0.3 "
                        + "* gl_Position.w;"), 0.2F), "a smaller target");
                assertNotEquals(0, bench.outOfPlace(after(stage, "gl_Position.z *= 0.9;"), 0.2F), "a nearer depth");
                assertNotEquals(0, bench.outOfPlace(after(stage, "gl_Position.x /= 0.0;"), 0.2F), "nowhere");
            }
        }
    }

    /** -Pchimera.placed.converted=(a folder of converted packs) prints which of them may leave terrain out. */
    @Test
    void convertedPacks() throws IOException {
        String converted = System.getProperty("chimera.placed.converted");
        assumeTrue(converted != null, "no converted packs given");
        assumeStores();
        try (HeadlessVulkan.Device gpu = device(); Bench bench = new Bench(gpu);
             Stream<Path> packs = Files.list(Path.of(converted))) {
            for (Path pack : packs.sorted().toList()) {
                Path stage = pack.resolve("gbuffers_terrain.vsh");
                if (!Files.exists(stage)) continue;
                String outcome;
                try {
                    outcome = bench.least(GlslVendorExtensions.forVulkan(Files.readString(stage),
                            PackDevice.current()));
                } catch (RuntimeException | AssertionError failure) {
                    outcome = "not run: " + failure.getMessage().lines().findFirst().orElse("");
                }
                boolean more = Files.exists(pack.resolve("gbuffers_terrain.gsh"))
                        || Files.exists(pack.resolve("gbuffers_terrain.tcs"));
                System.out.println("[placed] " + pack.getFileName() + ": " + outcome + (more ? "; extra stages" : ""));
            }
        }
    }

    private static String after(String stage, String code) {
        return GlslTokenRewriter.replaceIdentifiers(stage, Map.of("main", "authoredMain"))
                + "\nvoid main() { authoredMain(); " + code + " }\n";
    }

    private static void assumeStores() {
        HeadlessVulkan.assumeEnabled();
    }

    private static HeadlessVulkan.Device device() {
        return new HeadlessVulkan.Device("Chimera placed terrain test", VK_QUEUE_GRAPHICS_BIT, List.of(),
                physical -> List.of(), new HeadlessVulkan.Creation() {
            @Override
            public int createDevice(VkPhysicalDevice physical, VkDeviceCreateInfo create, PointerBuffer out) {
                create.pEnabledFeatures(VkPhysicalDeviceFeatures.calloc(MemoryStack.stackGet())
                        .vertexPipelineStoresAndAtomics(true).shaderInt64(true).shaderInt16(true)
                        .shaderFloat64(true).shaderImageGatherExtended(true));
                return HeadlessVulkan.Creation.super.createDevice(physical, create, out);
            }
        });
    }

    /** A stage's descriptor types by binding, none left out and the check's buffer last, and its blocks' members. */
    private record Bindings(Map<Integer, Integer> types, Map<Integer, String> blocks) {
        static Bindings of(String vertex) {
            Map<Integer, Integer> types = new TreeMap<>();
            Map<Integer, String> blocks = new TreeMap<>();
            Matcher matcher = BLOCK.matcher(vertex);
            while (matcher.find()) {
                types.put(Integer.parseInt(matcher.group(1)), VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER);
                blocks.put(Integer.parseInt(matcher.group(1)), matcher.group(2));
            }
            matcher = STORAGE.matcher(vertex);
            while (matcher.find()) types.put(Integer.parseInt(matcher.group(1)), VK_DESCRIPTOR_TYPE_STORAGE_BUFFER);
            matcher = SAMPLER.matcher(vertex);
            while (matcher.find()) {
                if (matcher.group(2).equals("3")) throw new IllegalStateException("reads a volume");
                types.put(Integer.parseInt(matcher.group(1)), VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
            }
            int last = types.keySet().stream().mapToInt(Integer::intValue).max().orElse(-1);
            for (int i = 0; i < last; i++) types.putIfAbsent(i, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER);
            types.put(last + 1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER);
            return new Bindings(types, blocks);
        }
    }

    /** Runs terrain stages over every block id, near the camera and 500 blocks off, at a few hours. */
    private static final class Bench implements AutoCloseable {
        private final HeadlessVulkan.Device gpu;
        private final HostBuffer vertices;
        private final HostBuffer indices;
        private final Map<String, float[]> values = new HashMap<>();
        private int compared;

        Bench(HeadlessVulkan.Device gpu) {
            this.gpu = gpu;
            vertices = new HostBuffer(gpu, (long) VERTICES * WORDS * 4, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
            indices = new HostBuffer(gpu, VERTICES * 6L, VK_BUFFER_USAGE_INDEX_BUFFER_BIT);
            Random random = new Random(3);
            for (int i = 0; i < VERTICES; i++) {
                int at = i * WORDS * 4;
                int quad = i / 4;
                random.setSeed(quad);
                float[] corner = {random.nextInt(16), random.nextInt(16), random.nextInt(16)};
                corner[quad % 3] += i % 4 == 1 || i % 4 == 2 ? 1 : 0;
                corner[(quad + 1) % 3] += i % 4 >= 2 ? 1 : 0;
                for (int axis = 0; axis < 3; axis++) {
                    vertices.mapped.putShort(at + axis * 2, (short) (int) (corner[axis] * 2048 - 8192));
                }
                vertices.mapped.putShort(at + 6, (short) 0xF0F0).putInt(at + 8, -1);
                vertices.mapped.putShort(at + 12, (short) (i % 4 == 1 || i % 4 == 2 ? 600 : 500))
                        .putShort(at + 14, (short) (i % 4 >= 2 ? 600 : 500));
                // the block's id plus one, then whether it is a fluid
                vertices.mapped.putInt(at + 16, quad << 1);
                vertices.mapped.putShort(at + 20, (short) 550).putShort(at + 22, (short) 550);
                vertices.mapped.putInt(at + 24, random.nextInt() & 0x0F1F1F1F).putInt(at + 28, 0x00007F00);
            }
            for (int i = 0; i < VERTICES * 6 / 4; i++) {
                indices.mapped.putInt(i * 4, i / 6 * 4 + new int[]{0, 1, 2, 0, 2, 3}[i % 6]);
            }
            frame(0, 0);
        }

        private void frame(float time, float rain) {
            Matrix4f view = new Matrix4f().rotateX(0.3F).rotateY(0.8F);
            Matrix4f gl = new Matrix4f().perspective(1.2F, 1, 0.05F, 2048);
            Matrix4f clip = new Matrix4f().perspective(1.2F, 1, 0.05F, 2048, true).mul(view);
            matrix("MVP", clip);
            for (String name : List.of("gbufferModelView", "gbufferPreviousModelView", "chimeraNormalMatrix",
                    "shadowModelView")) matrix(name, view);
            for (String name : List.of("gbufferModelViewInverse", "chimeraModelViewInverse",
                    "shadowModelViewInverse")) matrix(name, new Matrix4f(view).invert());
            for (String name : List.of("gbufferProjection", "gbufferPreviousProjection")) matrix(name, gl);
            matrix("gbufferProjectionInverse", new Matrix4f(gl).invert());
            matrix("LightMVP", clip);
            matrix("shadowProjection", new Matrix4f().ortho(-128, 128, -128, 128, 0.05F, 256));
            values.put("ChimeraCameraFraction", new float[]{0.3F, 0.7F, 0.1F, 0});
            for (String name : List.of("cameraPosition", "previousCameraPosition", "relativeEyePosition")) {
                values.put(name, new float[]{100.3F, 70.7F, -220.9F});
            }
            values.put("cameraPositionFract", new float[]{0.3F, 0.7F, 0.1F});
            values.put("eyePosition", new float[]{100.3F, 70.7F, -220.9F});
            values.put("relativeEyePosition", new float[]{0, 0, 0});
            for (String name : List.of("viewWidth", "viewHeight")) values.put(name, new float[]{SIZE});
            values.put("viewSize", new float[]{SIZE, SIZE});
            for (String name : List.of("pixelSizeX", "pixelSizeY")) values.put(name, new float[]{1F / SIZE});
            for (String name : List.of("texelSize", "resolutionInv")) {
                values.put(name, new float[]{1F / SIZE, 1F / SIZE});
            }
            values.put("aspectRatio", new float[]{1});
            values.put("near", new float[]{0.05F});
            values.put("far", new float[]{512});
            values.put("frameTimeCounter", new float[]{time});
            for (String name : List.of("rainStrength", "wetness", "rainFactor", "thunderStrength")) {
                values.put(name, new float[]{rain});
            }
            for (String name : List.of("sunPosition", "shadowLightPosition", "upPosition")) {
                values.put(name, new float[]{0, 100, 0});
            }
            for (String name : List.of("eyeBrightness", "eyeBrightnessSmooth")) {
                values.put(name, new float[]{Float.intBitsToFloat(240), Float.intBitsToFloat(240)});
            }
            values.put("frameCounter", new float[]{Float.intBitsToFloat((int) (time * 60))});
            values.put("framemod8", new float[]{Float.intBitsToFloat((int) (time * 60) % 8)});
            values.put("frameMod", new float[]{Float.intBitsToFloat((int) (time * 60) % 8)});
            values.put("worldTime", new float[]{Float.intBitsToFloat(6000)});
            values.put("atlasSize", new float[]{Float.intBitsToFloat(1024), Float.intBitsToFloat(1024)});
        }

        private void matrix(String name, Matrix4f value) {
            values.put(name, value.get(new float[16]));
        }

        /** The least allowance that passes, and what the next one below runs into. */
        String least(String vertex) {
            int below = 0;
            for (float allowance : ALLOWANCES) {
                int out = outOfPlace(vertex, allowance);
                if (out == 0) {
                    return "moves vertices up to " + allowance + " blocks" + (below == 0 ? "" : ", bits " + below);
                }
                below = out;
            }
            return "OUT OF PLACE, bits " + below;
        }

        /** The bits any vertex reports. */
        int outOfPlace(String vertex, float allowance) {
            int all = 0;
            for (float time : TIMES) {
                for (int rain = 0; rain < 2; rain++) {
                    frame(time, rain);
                    all |= run(vertex, allowance);
                }
            }
            return all;
        }

        private int run(String vertex, float allowance) {
            Bindings bindings = Bindings.of(vertex);
            int report = bindings.types.size() - 1;
            ObjectMotionOutput.Stages stages = PlacedTerrainStage.of(vertex, report);
            ByteBuffer first = GlslCompiler.compile("placed.vsh", stages.vertex(), Shaderc.shaderc_glsl_vertex_shader,
                    GlslCompiler.Settings.OPTIMIZED);
            ByteBuffer second = GlslCompiler.compile("placed.fsh", stages.fragment(),
                    Shaderc.shaderc_glsl_fragment_shader, GlslCompiler.Settings.OPTIMIZED);
            List<AutoCloseable> owned = new ArrayList<>();
            try (GpuDraw target = new GpuDraw(gpu, 16, 16);
                 HostBuffer found = new HostBuffer(gpu, 1 << 16, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
                 HostBuffer empty = new HostBuffer(gpu, 1 << 16, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
                         | VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
                 GpuImage image = new GpuImage(gpu, VK_FORMAT_R8G8B8A8_UNORM, 64, 64, VK_IMAGE_USAGE_SAMPLED_BIT
                         | VK_IMAGE_USAGE_TRANSFER_DST_BIT, VK_IMAGE_ASPECT_COLOR_BIT, VK_IMAGE_ASPECT_COLOR_BIT);
                 HostBuffer noise = new HostBuffer(gpu, 64 * 64 * 4, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
                 MemoryStack stack = MemoryStack.stackPush()) {
                target.pushConstants(12);
                Random random = new Random(7);
                for (int i = 0; i < 64 * 64; i++) noise.mapped.putInt(i * 4, random.nextInt());
                GpuDraw.Pipeline pipeline = target.pipeline(first, second, WORDS * 4, new int[]{
                        VK_FORMAT_R16G16B16A16_SINT, VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_R16G16_UINT,
                        VK_FORMAT_R32_SINT, VK_FORMAT_R16G16_UINT, VK_FORMAT_R32_SINT, VK_FORMAT_R8G8B8A8_SNORM},
                        new int[]{0, 8, 12, 16, 20, 24, 28}, false,
                        bindings.types.values().stream().mapToInt(Integer::intValue).toArray());
                for (Map.Entry<Integer, Integer> type : bindings.types.entrySet()) {
                    int binding = type.getKey();
                    if (type.getValue() == VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER) {
                        pipeline.descriptors.writeImage(binding, image, VK_IMAGE_LAYOUT_GENERAL);
                    } else if (binding == report) {
                        pipeline.descriptors.writeBuffer(binding, found);
                    } else if (bindings.blocks.containsKey(binding)) {
                        HostBuffer block = new HostBuffer(gpu, 1 << 14, VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
                        owned.add(block);
                        fill(block.mapped, bindings.blocks.get(binding));
                        pipeline.descriptors.writeBuffer(binding, block);
                    } else {
                        pipeline.descriptors.writeBuffer(binding, empty);
                    }
                }
                found.mapped.putFloat(0, allowance).putFloat(4, 3F / SIZE).putFloat(8, 3F / SIZE)
                        .putFloat(12, 8 * 0x1p-24F).putInt(PlacedTerrainStage.FOUND_OFFSET, 0)
                        .putInt(PlacedTerrainStage.COMPARED_OFFSET, 0);
                VkCommandBuffer command = gpu.begin();
                image.transition(stack, command, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL);
                vkCmdCopyBufferToImage(command, noise.buffer, image.image, VK_IMAGE_LAYOUT_GENERAL,
                        image.region(stack));
                image.transition(stack, command, VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_GENERAL);
                target.begin(stack, command, 0, 0, 0, 1);
                Vector3f[] places = {new Vector3f(-8.3F, -9.7F, -8.1F), new Vector3f(24, -40, -56),
                        new Vector3f(-200, 24, 136), new Vector3f(376, -72, -328), new Vector3f(-88, -56, 480)};
                for (Vector3f place : places) {
                    // the area's place, as VulkanMod pushes it: whole blocks less the camera's fraction, and the bias
                    pipeline.push(command, Math.round(place.x) + 4 - 0.3F, Math.round(place.y) + 4 - 0.7F,
                            Math.round(place.z) + 4 - 0.1F);
                    pipeline.draw(stack, command, vertices, indices, VERTICES * 6 / 4, 1, 0, 0, 0);
                }
                target.end(command);
                gpu.submitAndWait(stack);
                compared = found.mapped.getInt(PlacedTerrainStage.COMPARED_OFFSET);
                assertTrue(compared > VERTICES, "compared only " + compared);
                return found.mapped.getInt(PlacedTerrainStage.FOUND_OFFSET);
            } finally {
                MemoryUtil.memFree(first);
                MemoryUtil.memFree(second);
                owned.forEach(resource -> {
                    try {
                        resource.close();
                    } catch (Exception failure) {
                        throw new AssertionError(failure);
                    }
                });
            }
        }

        private void fill(ByteBuffer block, String body) {
            int end = 0;
            Matcher member = MEMBER.matcher(body);
            while (member.find()) {
                int[] type = TYPES.get(member.group(1).equals("bool") ? "int" : member.group(1));
                if (type == null) throw new IllegalStateException("a uniform of type " + member.group(1));
                end = (end + type[0] - 1) / type[0] * type[0];
                float[] value = values.get(member.group(2));
                for (int i = 0; value != null && i < Math.min(value.length, type[1] / 4); i++) {
                    block.putFloat(end + i * 4, value[i]);
                }
                end += type[1];
            }
        }

        @Override
        public void close() {
            vertices.close();
            indices.close();
        }
    }
}
