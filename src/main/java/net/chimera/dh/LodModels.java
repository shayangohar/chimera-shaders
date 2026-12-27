// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import java.nio.ByteBuffer;
import net.chimera.render.GrownBuffer;
import net.chimera.render.Uploads;
import org.lwjgl.system.MemoryUtil;

/** The corners of every block model's faces, which quad records name by number. */
final class LodModels {
    private static final int ENTRY_BYTES = 64;
    private static final int CORNER_BYTES = 16;
    /** The most that ten bits hold, in 256ths of a block. */
    private static final float SHIFT = 2;

    private final GrownBuffer entries = new GrownBuffer();
    private int room;
    private int written;
    /** How far any model so far reaches beyond its block, in blocks, and how far quads may shift them besides. */
    private float reach = SHIFT;

    /** Makes room, after which every entry is written again. */
    void resize(int entryCount) {
        room = entryCount;
        renew();
    }

    /** Distant Horizons starts from 0 again after it cleared its table, while frames may still read the old one. */
    void write(ByteBuffer data, int first, int count) {
        if (!data.isDirect()) throw new IllegalArgumentException("" + data);
        if (first < written) renew();
        entries.put(MemoryUtil.memAddress(data), (long) first * ENTRY_BYTES, (long) count * ENTRY_BYTES);
        written = first + count;
        for (int corner = 0; corner < count * ENTRY_BYTES; corner += CORNER_BYTES) {
            for (int axis = 0; axis < 3; axis++) {
                float place = MemoryUtil.memGetShort(MemoryUtil.memAddress(data) + corner + axis * 2L) / 256F;
                reach = Math.max(reach, SHIFT + Math.max(-place, place - 1));
            }
        }
    }

    float reach() {
        return reach;
    }

    /** New memory, zeroed, so that a quad naming an entry not written yet has no size. */
    private void renew() {
        long bytes = (long) room * ENTRY_BYTES;
        entries.free();
        entries.ensure(bytes);
        MemoryUtil.memSet(entries.address(), 0, bytes);
        entries.wrote(0, bytes);
        written = 0;
    }

    GrownBuffer buffer() {
        if (room == 0) resize(1);
        return entries;
    }

    void upload(Uploads uploads) {
        entries.upload(uploads);
    }
}
