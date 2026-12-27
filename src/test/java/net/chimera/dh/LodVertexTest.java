// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import com.seibel.distanthorizons.api.enums.rendering.EDhApiBlockMaterial;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiTerrainVertexFormat;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.LodQuadBuilder;
import com.seibel.distanthorizons.core.dataObjects.render.textures.BlockFaceTexture;
import com.seibel.distanthorizons.core.dataObjects.render.textures.BlockRenderSet;
import com.seibel.distanthorizons.core.dataObjects.render.textures.DhBlockModelQuad;
import com.seibel.distanthorizons.core.dataObjects.render.textures.DhModelQuadTable;
import com.seibel.distanthorizons.core.enums.EDhDirection;
import com.seibel.distanthorizons.core.util.objects.pooling.PhantomArrayList.PhantomArrayListCheckout;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IClientLevelWrapper;
import net.chimera.render.shader.GlslCompiler;
import net.chimera.testing.GpuCompute;
import net.chimera.testing.HeadlessVulkan;
import net.chimera.testing.HostBuffer;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.*;

/**
 * The decoder against Distant Horizons itself: its quad builder writes one made-up terrain as compact quads, and again
 * in its format with everything a vertex holds written out.
 */
final class LodVertexTest {
    private static final EDhApiTerrainVertexFormat COMPACT =
            EDhApiTerrainVertexFormat.INDEXED_POS_TEXTURE_SIZE_COLORS_OFFSET_BLOCK_MATERIAL_META;
    private static final EDhApiTerrainVertexFormat WRITTEN_OUT =
            EDhApiTerrainVertexFormat.POS_META_COLOR_MATERIAL_NORMAL_TEXTURE_OFFSET;
    private static final int DIRT = 0xFF6B4A2F;
    private static final EDhDirection[] SIDES = {EDhDirection.NORTH, EDhDirection.SOUTH, EDhDirection.WEST,
            EDhDirection.EAST};
    private static final float[][] ORIGINS = {{0, 0, 0}, {-812.25f, -90.5f, 377.75f}, {4096.5f, -64, -2048.25f}};
    private static final int FLOATS = 20;
    private static final String READ_ALL = """
            #version 460
            #define CHIMERA_DH_QUADS 0
            #define CHIMERA_DH_MODELS 1
            #define CHIMERA_DH_ORIGINS 2
            #define CHIMERA_DH_NO_VERTEX_INDEX
            layout(local_size_x = 64) in;
            layout(std430, binding = 3) writeonly buffer Vertices { vec4 vertices[]; };
            %s
            void main() {
                int index = int(gl_GlobalInvocationID.x);
                if (index >= vertices.length() / 5) return;
                ChimeraLodVertex vertex = chimera_lodVertexAt(index, (index >> 2) %% 3);
                vertices[index * 5] = vec4(vertex.position, vertex.tile);
                vertices[index * 5 + 1] = vertex.color;
                vertices[index * 5 + 2] = vec4(vertex.light, vertex.material, vertex.normalIndex);
                vertices[index * 5 + 3] = vec4(vertex.normal, vertex.flags);
                vertices[index * 5 + 4] = vec4(vertex.texCoord, vertex.blockId, 0.0);
            }
            """;

    private interface Terrain {
        void build(LodQuadBuilder builder);
    }

    private static IClientLevelWrapper level() {
        return (IClientLevelWrapper) Proxy.newProxyInstance(LodVertexTest.class.getClassLoader(),
                new Class<?>[]{IClientLevelWrapper.class}, (proxy, method, arguments) -> switch (method.getName()) {
                    case "getShade" -> 0.75f;
                    case "getDirtBlockColor" -> DIRT;
                    default -> throw new AssertionError(method.getName());
                });
    }

    /** The terrain in {@code format}: opaque quads, then see-through ones, then those without ambient occlusion. */
    private static byte[] written(EDhApiTerrainVertexFormat format, int detail, Terrain terrain) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (LodQuadBuilder builder = LodQuadBuilder.getBuilder(true, level(), new FormatOnly(format), (byte) detail)) {
            terrain.build(builder);
            builder.mergeQuads();
            for (int pass = 0; pass < 3; pass++) {
                try (PhantomArrayListCheckout checkout = LodQuadBuilder.ARRAY_LIST_POOL.checkoutByteBuffers(0)) {
                    List<ByteBuffer> buffers = switch (pass) {
                        case 0 -> builder.makeOpaqueVertexBuffers(checkout);
                        case 1 -> builder.makeTransparentVertexBuffers(checkout);
                        default -> builder.makeWithoutSsaoVertexBuffers(checkout);
                    };
                    for (ByteBuffer buffer : buffers) {
                        assertEquals(ByteOrder.nativeOrder(), buffer.order());
                        byte[] copy = new byte[buffer.remaining()];
                        buffer.get(copy);
                        bytes.writeBytes(copy);
                    }
                }
            }
        }
        return bytes.toByteArray();
    }

    private static String decoder() throws IOException {
        try (InputStream source = LodVertexTest.class.getResourceAsStream("/assets/chimera/dh/lod_vertex.glsl")) {
            return new String(source.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** What the decoder makes of {@code quads}, {@link #FLOATS} a vertex. */
    private static float[] decoded(byte[] quads) throws IOException {
        DhModelQuadTable.INSTANCE.resetPendingUploads();
        DhModelQuadTable.PendingEntries entries = DhModelQuadTable.INSTANCE.getAndClearPendingUploadEntries();
        int[] models = entries == null ? new int[DhModelQuadTable.WORDS_PER_ENTRY] : entries.words;
        int vertices = quads.length / 8;
        ByteBuffer module = GlslCompiler.compile("lod_vertex", READ_ALL.formatted(decoder()),
                Shaderc.shaderc_glsl_compute_shader, GlslCompiler.Settings.OPTIMIZED);
        int storage = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;
        try (HeadlessVulkan.Device gpu = new HeadlessVulkan.Device("chimera-lod-vertex", VK_QUEUE_COMPUTE_BIT);
                MemoryStack stack = MemoryStack.stackPush();
                HostBuffer records = new HostBuffer(gpu, quads.length, storage);
                HostBuffer table = new HostBuffer(gpu, models.length * 4L, storage);
                HostBuffer origins = new HostBuffer(gpu, ORIGINS.length * 16L, storage);
                HostBuffer read = new HostBuffer(gpu, vertices * FLOATS * 4L, storage);
                GpuCompute compute = new GpuCompute(gpu, module, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
                        VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
                        VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)) {
            records.mapped.put(quads);
            table.mapped.asIntBuffer().put(models);
            for (int i = 0; i < ORIGINS.length; i++) origins.mapped.asFloatBuffer().put(i * 4, ORIGINS[i]);
            compute.writeBuffer(0, records);
            compute.writeBuffer(1, table);
            compute.writeBuffer(2, origins);
            compute.writeBuffer(3, read);
            compute.dispatch(gpu.begin(), (vertices + 63) / 64, 1);
            gpu.submitAndWait(stack);
            float[] values = new float[vertices * FLOATS];
            read.mapped.asFloatBuffer().get(values);
            return values;
        } finally {
            MemoryUtil.memFree(module);
        }
    }

    /** Compares every vertex, and returns how many there were. */
    private static int matches(int detail, Terrain terrain) throws IOException {
        byte[] compact = written(COMPACT, detail, terrain);
        ByteBuffer expected = ByteBuffer.wrap(written(WRITTEN_OUT, detail, terrain)).order(ByteOrder.nativeOrder());
        float[] actual = decoded(compact);
        int vertices = expected.remaining() / WRITTEN_OUT.bytesPerVertex;
        assertEquals(vertices * FLOATS, actual.length);
        for (int i = 0; i < vertices; i++) {
            matches("detail " + detail + ", vertex " + i, expected.slice(i * 24, 24).order(ByteOrder.nativeOrder()),
                    ORIGINS[i / 4 % 3], actual, i * FLOATS);
        }
        return vertices;
    }

    private static void matches(String at, ByteBuffer vertex, float[] origin, float[] actual, int start) {
        int flags = vertex.get(19);
        boolean model = (flags & 1) != 0;
        int meta = vertex.getShort(6);
        float[] position = new float[3];
        for (int axis = 0; axis < 3; axis++) {
            short whole = vertex.getShort(axis * 2);
            position[axis] = (model ? whole : whole & 0xFFFF) + (vertex.get(16 + axis) & 255) / 256f + origin[axis];
            int micro = meta >> (8 + axis * 2) & 3;
            if (axis != 1 && micro != 0) position[axis] += micro == 1 ? 0.01f : -0.01f;
            if ((flags & 2) != 0) position[axis] *= 0.999f;
            assertEquals(position[axis], actual[start + axis], 0.0025f, at + ", position " + axis);
        }
        assertEquals(vertex.getShort(14) & 0xFFFF, actual[start + 3], at + ", tile");
        for (int channel = 0; channel < 4; channel++) {
            assertEquals((vertex.get(8 + channel) & 255) / 255f, actual[start + 4 + channel], 1e-5f, at + ", colour");
        }
        // the light map's columns are block light, its rows sky light
        assertEquals(meta >> 4 & 15, actual[start + 8], at + ", block light");
        assertEquals(meta & 15, actual[start + 9], at + ", sky light");
        assertEquals(vertex.get(12) & 255, actual[start + 10], at + ", material");
        int face = vertex.get(13);
        assertEquals(face, actual[start + 11], at + ", face");
        assertEquals(model, ((int) actual[start + 15] & 1) != 0, at + ", whole texture");
        if (model) {
            assertEquals((vertex.get(20) & 255) / 255f, actual[start + 16], 1e-5f, at + ", u");
            assertEquals((vertex.get(21) & 255) / 255f, actual[start + 17], 1e-5f, at + ", v");
        }
        if (((int) actual[start + 15] & 2) == 0) {
            for (EDhDirection side : EDhDirection.ALL) {
                if (side.faceIndex != face) continue;
                assertArrayEquals(new float[]{side.normal.x, side.normal.y, side.normal.z},
                        new float[]{actual[start + 12], actual[start + 13], actual[start + 14]}, at + ", normal");
            }
        }
    }

    private static int colour(Random random) {
        return (random.nextInt(4) == 0 ? 100 + random.nextInt(100) : 255) << 24 | random.nextInt(0x1000000);
    }

    private static byte material(Random random) {
        EDhApiBlockMaterial[] materials = EDhApiBlockMaterial.values();
        return materials[random.nextInt(materials.length)].index;
    }

    private static short number(Random random, int limit) {
        return (short) random.nextInt(limit);
    }

    /** Faces of columns: all six sides, sunken water, stretched textures, and runs that merge. */
    private static void columns(LodQuadBuilder builder, int seed) {
        Random random = new Random(seed);
        for (int i = 0; i < 400; i++) {
            short x = number(random, 64);
            short z = number(random, 64);
            // the written-out format can't sink a face at the bottom of the world
            short y = (short) (1 + random.nextInt(4000));
            int colour = colour(random);
            short tile = (short) (random.nextInt(3) == 0 ? 0 : random.nextInt(60000));
            byte material = material(random);
            int block = random.nextInt(1 << 24);
            byte sky = (byte) random.nextInt(16);
            byte lamp = (byte) random.nextInt(16);
            short drops = (short) (random.nextInt(3) == 0 ? random.nextInt(0x10000) : 0);
            builder.addQuadUp(x, y, z, (short) 1, colour, tile, material, block, sky, lamp, drops);
            builder.addQuadDown(x, y, z, (short) 1, colour, tile, material, block, sky, lamp);
            builder.addQuadAdj(SIDES[i % 4], x, y, z, (short) (1 + random.nextInt(3)), (short) (1 + random.nextInt(90)),
                    colour, tile, material, block, sky, lamp, drops, null, random.nextInt(4) == 0);
        }
        for (short x = 0; x < 64; x++) {
            for (short z = 0; z < 64; z++) {
                builder.addQuadUp(x, (short) 70, z, (short) 1, 0xFF20A040, (short) 7, (byte) 3, 12, (byte) 15,
                        (byte) 0, (short) 0);
            }
        }
    }

    private static DhBlockModelQuad model(Random random, EDhDirection hiddenBy) {
        float[][] corners = new float[3][4];
        float[][] coordinates = new float[2][4];
        for (int corner = 0; corner < 4; corner++) {
            for (float[] axis : corners) axis[corner] = random.nextFloat() * 2 - 0.5f;
            for (float[] axis : coordinates) axis[corner] = random.nextFloat();
        }
        return new DhBlockModelQuad(corners[0], corners[1], corners[2], coordinates[0], coordinates[1],
                BlockFaceTexture.createSolidColor(-1), hiddenBy, false, null, random.nextBoolean());
    }

    /** The lower half of a block's side, which water round it is cut along. */
    private static BlockRenderSet lowerHalf(EDhDirection side) {
        boolean acrossZ = side.axis == EDhDirection.Axis.X;
        float edge = side.axisDirection == EDhDirection.AxisDirection.POSITIVE ? 1 : 0;
        float[] across = {0, 0, 1, 1};
        float[] up = {0, 0.5f, 0.5f, 0};
        float[] at = {edge, edge, edge, edge};
        DhBlockModelQuad quad = new DhBlockModelQuad(acrossZ ? at : across, up, acrossZ ? across : at, across, up,
                BlockFaceTexture.createSolidColor(-1), side, false, null, true);
        return new BlockRenderSet(new short[6], new int[6], new DhBlockModelQuad[]{quad}, new short[1], new int[1],
                null);
    }

    /** Blocks drawn as their models, moved off their grid, flat ones, and the water round them. */
    private static void models(LodQuadBuilder builder) {
        Random random = new Random(5);
        for (int i = 0; i < 600; i++) {
            short x = number(random, 64);
            short y = number(random, 384);
            short z = number(random, 64);
            int colour = colour(random);
            short tile = (short) (1 + random.nextInt(500));
            byte material = material(random);
            int block = random.nextInt(1 << 24);
            byte sky = (byte) random.nextInt(16);
            byte lamp = (byte) random.nextInt(16);
            builder.addModelQuad(model(random, null), x, y, z, random.nextInt(200) - 100, random.nextInt(200) - 100,
                    random.nextInt(200) - 100, colour, tile, material, block, sky, lamp, random.nextInt(3) == 0);
            EDhDirection side = SIDES[i % 4];
            // a side quad names the column beyond it where the side faces up its axis
            builder.addQuadAdj(side, (short) (x + (side == EDhDirection.EAST ? 1 : 0)), y,
                    (short) (z + (side == EDhDirection.SOUTH ? 1 : 0)), (short) 1, (short) (1 + random.nextInt(3)),
                    colour, tile, material, block, sky, lamp, (short) random.nextInt(0x10000), lowerHalf(side), false);
        }
    }

    @Test
    void columnsReadAsDistantHorizonsWritesThem() throws IOException {
        HeadlessVulkan.assumeEnabled();
        for (int detail : new int[]{0, 1, 4, 8}) {
            int vertices = matches(detail, builder -> columns(builder, detail));
            assertTrue(vertices > 4000, vertices + " vertices at detail " + detail);
        }
    }

    @Test
    void modelsReadAsDistantHorizonsWritesThem() throws IOException {
        HeadlessVulkan.assumeEnabled();
        assertTrue(matches(0, LodVertexTest::models) > 5000);
    }

    /** What only the compact format holds. */
    @Test
    void blockIdsAndFarDetailLevelsRead() throws IOException {
        HeadlessVulkan.assumeEnabled();
        float[] read = decoded(written(COMPACT, 14, builder -> builder.addQuadUp((short) 63, (short) 300, (short) 5,
                (short) 1, -1, (short) 0, (byte) 0, 0xABCDEF, (byte) 15, (byte) 0, (short) 0)));
        assertEquals(0xABCDEF, (int) read[18]);
        // the second corner is the far one along z
        assertArrayEquals(new float[]{63 * 16384 - 0.01f, 300, 6 * 16384 + 0.01f},
                new float[]{read[FLOATS], read[FLOATS + 1], read[FLOATS + 2]}, 0.1f);
    }

    /** A texture lies on a column's face as Minecraft lays it on a block's. */
    @Test
    void texturesLieAsOnBlocks() throws IOException {
        HeadlessVulkan.assumeEnabled();
        for (EDhDirection side : SIDES) {
            float[][] read = new float[2][];
            for (int whole = 0; whole < 2; whole++) {
                boolean stretched = whole == 1;
                read[whole] = decoded(written(COMPACT, 0, builder -> builder.addQuadAdj(side, (short) 3, (short) 9,
                        (short) 5, (short) 1, (short) 1, -1, (short) 4, (byte) 0, 0, (byte) 0, (byte) 0, (short) 0,
                        null, stretched)));
            }
            for (int corner = 0; corner < 4; corner++) {
                for (int axis = 16; axis < 18; axis++) {
                    float apart = read[0][corner * FLOATS + axis] - read[1][corner * FLOATS + axis];
                    float first = read[0][axis] - read[1][axis];
                    assertEquals(first, apart, side + ", corner " + corner);
                    assertEquals(Math.rint(apart), apart, side + ", corner " + corner);
                }
            }
        }
        // on a block's top the texture's rows run south, on its bottom north
        float[] top = decoded(written(COMPACT, 0, builder -> builder.addQuadUp((short) 3, (short) 9, (short) 5,
                (short) 1, -1, (short) 4, (byte) 0, 0, (byte) 0, (byte) 0, (short) 0)));
        float[] bottom = decoded(written(COMPACT, 0, builder -> builder.addQuadDown((short) 3, (short) 9, (short) 5,
                (short) 1, -1, (short) 4, (byte) 0, 0, (byte) 0, (byte) 0)));
        for (int corner = 0; corner < 4; corner++) {
            int at = corner * FLOATS;
            assertEquals(Math.round(top[at + 2]), Math.round(top[at + 17]), "top, corner " + corner);
            assertEquals(1 - Math.round(bottom[at + 2]), Math.round(bottom[at + 17]), "bottom, corner " + corner);
            assertEquals(Math.round(bottom[at]), Math.round(bottom[at + 16]), "bottom, corner " + corner);
        }
    }

    /** A model's normal is kept in two bytes. */
    @Test
    void modelNormalsPointOffTheirQuads() throws IOException {
        HeadlessVulkan.assumeEnabled();
        Random random = new Random(11);
        DhBlockModelQuad[] quads = new DhBlockModelQuad[200];
        for (int i = 0; i < quads.length; i++) quads[i] = model(random, null);
        float[] read = decoded(written(COMPACT, 0, builder -> {
            for (DhBlockModelQuad quad : quads) {
                quad.ambientOcclusion = true;
                builder.addModelQuad(quad, (short) 0, (short) 0, (short) 0, 0, 0, 0, -1, (short) 1, (byte) 0, 0,
                        (byte) 0, (byte) 0, false);
            }
        }));
        for (int i = 0; i < quads.length; i++) {
            Vector3f[] corners = new Vector3f[4];
            for (int corner = 0; corner < 4; corner++) {
                int[] from = quads[i].cornerPositions;
                corners[corner] = new Vector3f(from[corner * 3], from[corner * 3 + 1], from[corner * 3 + 2]);
            }
            Vector3f normal = corners[2].sub(corners[0]).cross(corners[3].sub(corners[1])).normalize();
            int at = i * 4 * FLOATS + 12;
            assertEquals(1, normal.dot(read[at], read[at + 1], read[at + 2]), 0.002f, "quad " + i);
        }
    }
}
