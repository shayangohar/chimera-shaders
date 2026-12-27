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

    private final int most;
    private LodPages.Range[] ranges = new LodPages.Range[256];
    private int[] sections = new int[256];
    private int count;

    /** @param quadsEach how many quads one record of a range draws */
    LodDraws(int quadsEach) {
        most = INDEXED_QUADS / quadsEach;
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
        for (int done = 0; done < range.quads; done += most) {
            sink.draw(range.start + done, Math.min(most, range.quads - done), sections[index]);
        }
    }
}
