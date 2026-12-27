// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import org.lwjgl.system.MemoryUtil;

/**
 * Distant Horizons' quads on the GPU, in a few large pages that sections share, so that draws of one page need no
 * binds between them. See-through quads have pages of their own, as they are drawn in order of distance. Render thread
 * only, in or between frames.
 */
final class LodPages {
    static final int QUAD_BYTES = 32;
    /** Holds sixteen of the largest buffers Distant Horizons uploads. */
    static final int STAGING_BYTES = 16 << 20;
    /** Ranges are multiples of this many quads, so that freed ones fit again. */
    private static final int STEP = 64;

    /** What a page holds; each kind has pages of its own. */
    enum Kind {
        SOLID(64 << 20), WATER(16 << 20),
        /** Clouds, beacon beams and what other mods add, as {@link LodBoxBuffer} packs them. */
        BOXES(2 << 20);

        final int pageBytes;

        Kind(int pageBytes) {
            this.pageBytes = pageBytes;
        }
    }

    /** One buffer of quads. */
    abstract static class Page {
        private final FreeRanges free;
        final Kind kind;

        Page(int bytes, Kind kind) {
            this.free = new FreeRanges(bytes / QUAD_BYTES);
            this.kind = kind;
        }

        /** Where the CPU writes it, or 0 when it can't. */
        abstract long address();

        /** No frame uses it any more. */
        abstract void destroy();
    }

    /** Quads in a page, until freed. */
    static final class Range {
        final Page page;
        /** In quads from the page's start. */
        final int start;
        final int quads;
        /** Null where all quads are drawn, however the camera stands to them. */
        LodFaces faces;

        Range(Page page, int start, int quads) {
            this.page = page;
            this.start = start;
            this.quads = quads;
        }

        private int taken() {
            return (quads + STEP - 1) / STEP * STEP;
        }
    }

    /** Bytes waiting in the staging memory for {@code range}. */
    record Copy(int from, Range range) {
        long target() {
            return (long) range.start * QUAD_BYTES;
        }

        int bytes() {
            return range.quads * QUAD_BYTES;
        }
    }

    /** The GPU's side of the store. */
    interface Memory {
        /** A new page, or null without room for one. */
        Page page(int bytes, Kind kind);

        /** Where the CPU writes the {@link #STAGING_BYTES} that copies read. */
        long staging();

        /** Submits {@code copies}, which the next frame's draws wait for. */
        void copy(List<Copy> copies);

        /** Waits for every copy submitted. */
        void awaitCopies();

        /** Runs {@code done} once the GPU has finished every frame that may have drawn before now. */
        void afterFrames(Runnable done);
    }

    private final Memory memory;
    private final List<Page> pages = new ArrayList<>();
    private final List<Copy> copies = new ArrayList<>();
    private int staged;

    LodPages(Memory memory) {
        this.memory = memory;
    }

    /** Keeps a copy of {@code quads}, or returns null without room for them. */
    Range store(ByteBuffer quads, Kind kind) {
        if (quads.remaining() > STAGING_BYTES || !quads.isDirect()) throw new IllegalArgumentException("" + quads);
        Range range = take(quads.remaining() / QUAD_BYTES, kind);
        if (range == null) return null;
        if (kind != Kind.BOXES) range.faces = LodFaces.of(MemoryUtil.memAddress(quads), range.quads);
        int bytes = range.quads * QUAD_BYTES;
        long mapped = range.page.address();
        if (mapped != 0) {
            MemoryUtil.memCopy(MemoryUtil.memAddress(quads), mapped + (long) range.start * QUAD_BYTES, bytes);
            return range;
        }
        if (staged + bytes > STAGING_BYTES) {
            submit();
            memory.awaitCopies();
            staged = 0;
        }
        MemoryUtil.memCopy(MemoryUtil.memAddress(quads), memory.staging() + staged, bytes);
        copies.add(new Copy(staged, range));
        staged += bytes;
        return range;
    }

    private Range take(int quads, Kind kind) {
        int taken = new Range(null, 0, quads).taken();
        for (Page page : pages) {
            int start = page.kind == kind ? page.free.take(taken) : -1;
            if (start >= 0) return new Range(page, start, quads);
        }
        Page page = memory.page(Math.max(kind.pageBytes, taken * QUAD_BYTES), kind);
        if (page == null) return null;
        pages.add(page);
        return new Range(page, page.free.take(taken), quads);
    }

    /** Hands what was stored to the GPU, before the draws that read it. */
    void submit() {
        if (copies.isEmpty()) return;
        memory.copy(copies);
        copies.clear();
    }

    /** Frames under way may still draw the range, so it is only taken again once they are done. */
    void free(Range range) {
        copies.removeIf(copy -> copy.range == range);
        memory.afterFrames(() -> give(range));
    }

    private void give(Range range) {
        Page page = range.page;
        page.free.give(range.start, range.taken());
        // the last page of its kind stays, as flying along empties and fills one all the time
        if (page.free.whole() && pages.stream().filter(other -> other.kind == page.kind).count() > 1) drop(page);
    }

    /** Lets go of pages that hold nothing. */
    void trim() {
        for (Page page : List.copyOf(pages)) {
            if (page.free.whole()) drop(page);
        }
    }

    private void drop(Page page) {
        pages.remove(page);
        page.destroy();
    }
}
