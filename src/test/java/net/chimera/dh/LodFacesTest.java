// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What is left out of a buffer that Distant Horizons' own builder wrote shows its back to the camera. */
public final class LodFacesTest {
    /** Farther from its plane than anything is drawn, so that a face this far behind its plane has to go. */
    private static final float CLEARLY = 3;

    /** The runs of {@code records} that may face a camera there, as first quads and counts; null for all of them. */
    public static List<int[]> facing(byte[] records, float x, float z) {
        ByteBuffer copy = ByteBuffer.allocateDirect(records.length).put(records).flip();
        LodFaces faces = LodFaces.of(MemoryUtil.memAddress(copy), records.length / 32);
        if (faces == null) return null;
        List<int[]> runs = new ArrayList<>();
        faces.facing(x, z, (first, quads) -> runs.add(new int[]{first, quads}));
        return runs;
    }

    /** How far in front of the quad's plane the camera is, in blocks. */
    private static float before(ByteBuffer records, int quad, float x, float y, float z) {
        int bits = records.getInt(quad * 32 + 28);
        int scale = 1 << (bits >> 16 & 255);
        return switch (bits >> 8 & 7) {
            case 0 -> (records.getInt(quad * 32) >>> 16) - y;
            case 1 -> y - (records.getInt(quad * 32) >>> 16);
            case 2 -> (records.getInt(quad * 32 + 4) & 0xFFFF) * scale - z;
            case 3 -> z - (records.getInt(quad * 32 + 4) & 0xFFFF) * scale;
            case 4 -> (records.getInt(quad * 32) & 0xFFFF) * scale - x;
            default -> x - (records.getInt(quad * 32) & 0xFFFF) * scale;
        };
    }

    private static boolean[] drawn(List<int[]> runs, int quads) {
        assertTrue(runs.size() <= 4, runs.size() + " runs");
        boolean[] drawn = new boolean[quads];
        int end = 0;
        for (int[] run : runs) {
            assertTrue(run[0] >= end && run[1] > 0, "in order");
            end = run[0] + run[1];
            Arrays.fill(drawn, run[0], end, true);
        }
        return drawn;
    }

    @Test
    void onlyFacesTurnedAwayAreLeftOut() {
        Random random = new Random(3);
        for (int detail : new int[]{0, 2, 4}) {
            int width = 64 << detail;
            byte[] hills = Quads.compact(detail, Quads.hills(40, 100, 200, 255, (byte) 0));
            ByteBuffer records = ByteBuffer.wrap(hills).order(ByteOrder.nativeOrder());
            int quads = hills.length / 32;
            assertTrue(quads > 10_000, quads + " quads");
            for (int i = 0; i < 200; i++) {
                float x = (random.nextFloat() * 3 - 1) * width;
                float y = random.nextFloat() * 300;
                float z = (random.nextFloat() * 3 - 1) * width;
                boolean[] drawn = drawn(facing(hills, x, z), quads);
                for (int quad = 0; quad < quads; quad++) {
                    float before = before(records, quad, x, y, z);
                    String where = "quad " + quad + ", " + before + " in front from " + x + ", " + y + ", " + z;
                    boolean level = (hills[quad * 32 + 29] & 7) < 2;
                    if (before > -1 || level) assertTrue(drawn[quad], where);
                    else if (before < -CLEARLY) assertTrue(!drawn[quad], where);
                }
            }
        }
    }

    /** Block models have no one side, and come after the faces. */
    @Test
    void modelsAlwaysDraw() {
        byte[] hills = Quads.compact(0, Quads.hills(40, 100, 200, 255, (byte) 0));
        byte[] both = Arrays.copyOf(hills, hills.length + 5 * 32);
        ByteBuffer records = ByteBuffer.wrap(both).order(ByteOrder.nativeOrder());
        for (int quad = hills.length / 32; quad < both.length / 32; quad++) records.putInt(quad * 32 + 28, 8 << 8 | 1);
        List<int[]> runs = facing(both, 1000, 1000);
        int[] last = runs.get(runs.size() - 1);
        assertEquals(both.length / 32, last[0] + last[1]);
        assertTrue(last[1] >= 5);
    }

    @Test
    void anotherOrderIsNotTaken() {
        byte[] hills = Quads.compact(0, Quads.hills(40, 100, 200, 255, (byte) 0));
        assertNotNull(facing(hills, 0, 0));
        byte[] mixed = hills.clone();
        System.arraycopy(hills, 0, mixed, hills.length - 32, 32);
        assertNull(facing(mixed, 0, 0), "a direction after a later one");
        ByteBuffer records = ByteBuffer.wrap(mixed).order(ByteOrder.nativeOrder());
        int first = 0;
        while (hills[first * 32 + 29] != 1) first++;
        int last = first;
        while (hills[last * 32 + 29] == 1) last++;
        records.put(0, hills).put(first * 32, hills, last * 32 - 32, 32);
        assertNull(facing(mixed, 0, 0), "a plane after a higher one");
    }
}
