// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import com.seibel.distanthorizons.api.enums.rendering.EDhApiTerrainVertexFormat;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.LodQuadBuilder;
import com.seibel.distanthorizons.core.dataObjects.render.textures.DhModelQuadTable;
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

    /** The model table for every quad written so far. */
    public static int[] models() {
        DhModelQuadTable.INSTANCE.resetPendingUploads();
        DhModelQuadTable.PendingEntries entries = DhModelQuadTable.INSTANCE.getAndClearPendingUploadEntries();
        return entries == null ? new int[DhModelQuadTable.WORDS_PER_ENTRY] : entries.words;
    }
}
