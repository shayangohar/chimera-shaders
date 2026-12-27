// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import java.util.Arrays;

/** One pass's draws, added in the order Distant Horizons lists sections: near to far. */
final class LodDraws {
    /** The quads VulkanMod's shared index buffer has indices for. */
    static final int INDEXED_QUADS = 16384;

    /** Takes the draws, told about each page before the draws in it. */
    interface Sink {
        void page(LodPages.Page page);

        void draw(int first, int records, int section);
    }

    /** Picks what to draw. */
    interface Eye {
        /** Gives {@code run} the quads of a section's buffer that may show. */
        void show(int section, LodFaces buffer, LodFaces.Run run);
    }

    private final int most;
    private final Eye eye;
    private LodPages.Range[] ranges = new LodPages.Range[256];
    private int[] sections = new int[256];
    private int count;

    /** @param quadsEach how many quads one record of a range draws */
    LodDraws(int quadsEach) {
        this(quadsEach, null);
    }

    /** @param eye picks among the quads of the buffers whose faces are known; null for all of them */
    LodDraws(int quadsEach, Eye eye) {
        most = INDEXED_QUADS / quadsEach;
        this.eye = eye;
    }

    void add(LodPages.Range range, int section) {
        if (count == ranges.length) {
            ranges = Arrays.copyOf(ranges, count * 2);
            sections = Arrays.copyOf(sections, count * 2);
        }
        ranges[count] = range;
        sections[count++] = section;
    }

    int count() {
        return count;
    }

    void clear() {
        // a range that is freed later must not be kept alive by an old frame
        Arrays.fill(ranges, 0, count, null);
        count = 0;
    }

    /** Page after page, near to far in each. */
    void byPage(Sink sink) {
        boolean[] drawn = new boolean[count];
        for (int first = 0; first < count; first++) {
            if (drawn[first]) continue;
            LodPages.Page page = ranges[first].page;
            sink.page(page);
            for (int i = first; i < count; i++) {
                if (drawn[i] || ranges[i].page != page) continue;
                drawn[i] = true;
                draw(sink, i);
            }
        }
    }

    /** Far to near, whatever the page, for what blends. */
    void farToNear(Sink sink) {
        LodPages.Page page = null;
        for (int i = count - 1; i >= 0; i--) {
            if (ranges[i].page != page) {
                page = ranges[i].page;
                sink.page(page);
            }
            draw(sink, i);
        }
    }

    private void draw(Sink sink, int index) {
        LodPages.Range range = ranges[index];
        int section = sections[index];
        if (eye == null || range.faces == null) {
            draw(sink, range.start, range.quads, section);
        } else {
            eye.show(section, range.faces, (first, quads) -> draw(sink, range.start + first, quads, section));
        }
    }

    private void draw(Sink sink, int first, int records, int section) {
        for (int done = 0; done < records; done += most) {
            sink.draw(first + done, Math.min(most, records - done), section);
        }
    }
}
