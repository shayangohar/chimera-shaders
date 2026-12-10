// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's LightStorage, LightLut and LightDataCollector, Copyright (c) 2021-2024 Jozufozu, MIT;
// see NOTICE.

package net.chimera.flywheel;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.function.BiConsumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import org.lwjgl.system.MemoryUtil;

/**
 * The light around moving structures, laid out for the shaders' lookup: every section a visual asked for, as the
 * 18 blocks cubed that take in its neighbours' edges, and a table from a section's position to its place.
 */
final class LightSections {
    /** A level's light and the blocks that stop it. */
    interface Source {
        /** From 0 to 15. */
        int block(int x, int y, int z);

        /** From 0 to 15. */
        int sky(int x, int y, int z);

        boolean solid(int x, int y, int z);
    }

    private static final int SIDE = 18;
    private static final int BLOCKS = SIDE * SIDE * SIDE;
    /** One bit a block, in whole ints. */
    static final int SOLID_BYTES = (BLOCKS + Integer.SIZE - 1) / Integer.SIZE * Integer.BYTES;
    /** The solid bits, then a byte a block: block light in the low half and sky light in the high. */
    static final int SECTION_BYTES = SOLID_BYTES + BLOCKS;
    /** The table of no sections: its first layer starts at 0 and holds nothing. */
    private static final int[] EMPTY = {0, 0};

    private final Long2IntOpenHashMap places = new Long2IntOpenHashMap();
    private final IntArrayList freed = new IntArrayList();
    private final LongSet updated = new LongOpenHashSet();
    /** The sections the visuals now want, until taken up; set from Flywheel's frame plan. */
    private volatile LongSet requested;
    private long data;
    private int capacity;
    private int used;
    private int[] table = EMPTY;
    private long version;

    LightSections() {
        places.defaultReturnValue(-1);
    }

    static Source of(LevelAccessor level) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        return new Source() {
            @Override
            public int block(int x, int y, int z) {
                return level.getBrightness(LightLayer.BLOCK, pos.set(x, y, z));
            }

            @Override
            public int sky(int x, int y, int z) {
                return level.getBrightness(LightLayer.SKY, pos.set(x, y, z));
            }

            @Override
            public boolean solid(int x, int y, int z) {
                BlockState state = level.getBlockState(pos.set(x, y, z));
                return state.canOcclude() && state.isCollisionShapeFullBlock(level, pos);
            }
        };
    }

    /** {@code sections} are all that is wanted from now on. */
    void request(LongSet sections) {
        requested = sections;
    }

    /** Light changed somewhere in {@code section}. */
    void updated(long section) {
        updated.add(section);
    }

    /** Takes up what was requested and what changed; on the render thread, before a frame's draws. */
    void prepare(Source source) {
        LongSet wanted = requested;
        if (wanted == null && updated.isEmpty()) return;
        requested = null;
        boolean moved = wanted != null && dropAllBut(wanted);
        LongSet stale = new LongOpenHashSet();
        if (wanted != null) {
            for (long section : wanted) {
                if (!places.containsKey(section)) stale.add(section);
            }
        }
        for (long section : updated) {
            // a section holds its neighbours' edges, so they change with it
            for (int near = 0; near < 27; near++) {
                long neighbour = SectionPos.offset(section, near % 3 - 1, near / 3 % 3 - 1, near / 9 - 1);
                if (places.containsKey(neighbour)) stale.add(neighbour);
            }
        }
        updated.clear();
        for (long section : stale) moved |= collect(source, section);
        if (moved) table = flatten();
        if (moved || !stale.isEmpty()) version++;
    }

    /** True when a section lost its place. */
    private boolean dropAllBut(LongSet wanted) {
        int before = places.size();
        places.long2IntEntrySet().removeIf(entry -> {
            if (wanted.contains(entry.getLongKey())) return false;
            freed.add(entry.getIntValue());
            return true;
        });
        return places.size() != before;
    }

    /** Reads {@code section} afresh; true when it had no place before. */
    private boolean collect(Source source, long section) {
        int place = places.get(section);
        boolean placed = place < 0;
        if (placed) {
            place = freed.isEmpty() ? used++ : freed.popInt();
            places.put(section, place);
            grow();
        }
        long at = data + (long) place * SECTION_BYTES;
        MemoryUtil.memSet(at, 0, SECTION_BYTES);
        int minX = SectionPos.sectionToBlockCoord(SectionPos.x(section)) - 1;
        int minY = SectionPos.sectionToBlockCoord(SectionPos.y(section)) - 1;
        int minZ = SectionPos.sectionToBlockCoord(SectionPos.z(section)) - 1;
        // x runs fastest, then z, then y
        for (int index = 0; index < BLOCKS; index++) {
            int x = minX + index % SIDE;
            int y = minY + index / (SIDE * SIDE);
            int z = minZ + index / SIDE % SIDE;
            if (source.solid(x, y, z)) {
                long word = at + (index >> 5) * (long) Integer.BYTES;
                MemoryUtil.memPutInt(word, MemoryUtil.memGetInt(word) | 1 << (index & 31));
            }
            MemoryUtil.memPutByte(at + SOLID_BYTES + index,
                    (byte) (source.block(x, y, z) & 0xF | (source.sky(x, y, z) & 0xF) << 4));
        }
        return placed;
    }

    private void grow() {
        if (used <= capacity) return;
        capacity = Math.max(16, capacity * 2);
        data = MemoryUtil.nmemReallocChecked(data, (long) capacity * SECTION_BYTES);
    }

    /**
     * The table as the shaders walk it, by y, then x, then z. A layer is its first coordinate, its length, and
     * for each coordinate where the next layer starts, or in the last layer the section's place plus one; zero
     * is nothing there.
     */
    private int[] flatten() {
        if (places.isEmpty()) return EMPTY;
        SortedMap<Integer, SortedMap<Integer, SortedMap<Integer, Integer>>> byY = new TreeMap<>();
        for (Long2IntMap.Entry entry : places.long2IntEntrySet()) {
            long section = entry.getLongKey();
            byY.computeIfAbsent(SectionPos.y(section), y -> new TreeMap<>())
                    .computeIfAbsent(SectionPos.x(section), x -> new TreeMap<>())
                    .put(SectionPos.z(section), entry.getIntValue() + 1);
        }
        IntArrayList out = new IntArrayList();
        layer(out, byY, (ys, byX) -> layer(ys, byX, (xs, byZ) -> layer(xs, byZ, (zs, place) -> {})));
        return out.toIntArray();
    }

    /** Writes a layer; {@code next} writes what an entry points at, which for a place is nothing. */
    private static <T> void layer(IntArrayList out, SortedMap<Integer, T> entries, BiConsumer<IntArrayList, T> next) {
        int first = entries.firstKey();
        int slots = out.size() + 2;
        out.add(first);
        out.add(entries.lastKey() - first + 1);
        out.size(slots + entries.lastKey() - first + 1);
        entries.forEach((coordinate, entry) -> {
            int value = entry instanceof Integer place ? place.intValue() : out.size();
            out.set(slots + coordinate - first, value);
            next.accept(out, entry);
        });
    }

    int[] table() {
        return table;
    }

    /** The sections' data, {@link #SECTION_BYTES} each, in the order of their places. */
    long data() {
        return data;
    }

    long dataBytes() {
        return (long) used * SECTION_BYTES;
    }

    /** Changes whenever the table or the data does. */
    long version() {
        return version;
    }

    void delete() {
        MemoryUtil.nmemFree(data);
        data = 0;
    }
}
