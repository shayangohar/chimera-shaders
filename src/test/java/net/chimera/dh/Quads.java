// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import com.seibel.distanthorizons.api.enums.rendering.EDhApiTerrainVertexFormat;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.LodQuadBuilder;
import com.seibel.distanthorizons.core.dataObjects.render.textures.DhModelQuadTable;
import com.seibel.distanthorizons.core.enums.EDhDirection;
import com.seibel.distanthorizons.core.util.objects.pooling.PhantomArrayList.PhantomArrayListCheckout;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IClientLevelWrapper;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Made-up terrain as Distant Horizons' own quad builder writes it. */
public final class Quads {
    private static final int DIRT = 0xFF6B4A2F;

    private Quads() {}

    public interface Terrain {
        void build(LodQuadBuilder builder);
    }

    private static IClientLevelWrapper level() {
        return (IClientLevelWrapper) Proxy.newProxyInstance(Quads.class.getClassLoader(),
                new Class<?>[]{IClientLevelWrapper.class}, (proxy, method, arguments) -> switch (method.getName()) {
                    case "getShade" -> 0.75f;
                    case "getDirtBlockColor" -> DIRT;
                    default -> throw new AssertionError(method.getName());
                });
    }

    /** The terrain in {@code format}: opaque quads, then see-through ones, then those without ambient occlusion. */
    static byte[] written(EDhApiTerrainVertexFormat format, int detail, Terrain terrain) {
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

    /** The terrain as Chimera's engine asks for it. */
    public static byte[] compact(int detail, Terrain terrain) {
        return written(EDhApiTerrainVertexFormat.INDEXED_POS_TEXTURE_SIZE_COLORS_OFFSET_BLOCK_MATERIAL_META, detail,
                terrain);
    }

    /**
     * Hills of 64 columns each way with every face that shows, from {@code low} to {@code low} + {@code high} blocks,
     * under a roof with a hole at {@code roof}. No two quads of a kind are merged.
     */
    public static Terrain hills(int low, int high, int roof, int alpha, byte material) {
        return builder -> {
            for (int x = 0; x < 64; x++) {
                for (int z = 0; z < 64; z++) {
                    int height = height(x, z, low, high);
                    int colour = alpha << 24 | 0x406080 + (x * 7 + z * 13) % 31 * 0x010203 + (x + z) % 2;
                    builder.addQuadUp((short) x, (short) height, (short) z, (short) 1, colour, (short) 0, material, 0,
                            (byte) 15, (byte) 0, (short) 0);
                    for (EDhDirection side : EDhDirection.CARDINAL_COMPASS) {
                        int beside = height(x + side.normal.x, z + side.normal.z, low, high);
                        if (beside >= height) continue;
                        // a face lies on its own side of the column
                        builder.addQuadAdj(side, (short) (x + Math.max(side.normal.x, 0)), (short) beside,
                                (short) (z + Math.max(side.normal.z, 0)), (short) 1, (short) (height - beside),
                                colour + 0x201000 * (side.faceIndex - 1), (short) 0, material, 0, (byte) 15, (byte) 0,
                                (short) 0, null, false);
                    }
                    if (Math.abs(x - 32) < 9 && Math.abs(z - 32) < 9) continue;
                    builder.addQuadDown((short) x, (short) roof, (short) z, (short) 1, colour ^ 0x808080, (short) 0,
                            material, 0, (byte) 15, (byte) 0);
                }
            }
        };
    }

    private static int height(int x, int z, int low, int high) {
        if (x < 0 || z < 0 || x > 63 || z > 63) return low;
        return low + (int) ((2 + Math.sin(x * 0.31) + Math.cos(z * 0.23 + x * 0.05)) / 4 * high);
    }

    /** The model table for every quad written so far. */
    public static int[] models() {
        DhModelQuadTable.INSTANCE.resetPendingUploads();
        DhModelQuadTable.PendingEntries entries = DhModelQuadTable.INSTANCE.getAndClearPendingUploadEntries();
        return entries == null ? new int[DhModelQuadTable.WORDS_PER_ENTRY] : entries.words;
    }
}
