// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's LightStorage, LightLut and LightDataCollector, Copyright (c) 2021-2024 Jozufozu, MIT;
// see NOTICE.

package net.chimera.flywheel;

import it.unimi.dsi.fastutil.ints.Int2IntMap;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.Arrays;
import java.util.SortedMap;
import java.util.TreeMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import org.lwjgl.system.MemoryUtil;

/**
 * The level's light where visuals asked for it, laid out for the shaders' lookup: each section as the 18 blocks
 * cubed that take in its neighbours' edges, and a table from a section's position to its place. A ship's sections
 * have a table of their own after the level's, since they lie a million sections out.
 */
final class LightSections {
    /** A level's light and the blocks that stop it. */
    @FunctionalInterface
    interface Source {
        /** Block light in the low four bits, sky light in the next four, and {@link #SOLID} where light stops. */
        int at(int x, int y, int z);

        /** The scene that sections at x, z belong to; null for the level itself. */
        default Scene scene(int x, int z) {
            return null;
        }
    }

    /**
     * A ship's part of the light.
     *
     * @param id above 0, and the ship's alone
     * @param x  the section its lookups count from, as is {@code z}
     */
    record Scene(int id, int x, int z) {
    }

    static final int SOLID = 1 << 8;
    private static final int SIDE = 18;
    private static final int BLOCKS = SIDE * SIDE * SIDE;
    /** One bit a block, in whole ints. */
    static final int SOLID_BYTES = (BLOCKS + Integer.SIZE - 1) / Integer.SIZE * Integer.BYTES;
    /** The solid bits, then a byte a block: block light in the low half and sky light in the high. */
    static final int SECTION_BYTES = SOLID_BYTES + BLOCKS;
    /** A layer that starts at 0 and holds nothing; alone, the table of no sections. */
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
    private final Int2IntMap sceneStarts = new Int2IntOpenHashMap();
    private long version;

    LightSections() {
        places.defaultReturnValue(-1);
    }

    static Source of(LevelAccessor level) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        return (x, y, z) -> {
            BlockState state = level.getBlockState(pos.set(x, y, z));
            boolean solid = state.canOcclude() && state.isCollisionShapeFullBlock(level, pos);
            return level.getBrightness(LightLayer.BLOCK, pos) | level.getBrightness(LightLayer.SKY, pos) << 4
                    | (solid ? SOLID : 0);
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
        if (wanted == null && (updated.isEmpty() || places.isEmpty())) {
            // without Create no visual asks for light, though the level's goes on changing
            updated.clear();
            return;
        }
        requested = null;
        if (wanted != null) dropAllBut(wanted);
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
        for (long section : stale) collect(source, section);
        // whenever asked, as a ship may come back with another number and the same sections
        int[] laidOut = wanted == null ? table : flatten(source);
        if (!stale.isEmpty() || !Arrays.equals(laidOut, table)) version++;
        table = laidOut;
    }

    private void dropAllBut(LongSet wanted) {
        places.long2IntEntrySet().removeIf(entry -> {
            if (wanted.contains(entry.getLongKey())) return false;
            freed.add(entry.getIntValue());
            return true;
        });
    }

    /** Reads {@code section} afresh, giving it a place when it has none. */
    private void collect(Source source, long section) {
        int place = places.get(section);
        if (place < 0) {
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
            int read = source.at(x, y, z);
            if ((read & SOLID) != 0) {
                long word = at + (index >> 5) * (long) Integer.BYTES;
                MemoryUtil.memPutInt(word, MemoryUtil.memGetInt(word) | 1 << (index & 31));
            }
            MemoryUtil.memPutByte(at + SOLID_BYTES + index, (byte) read);
        }
    }

    private void grow() {
        if (used <= capacity) return;
        capacity = Math.max(16, capacity * 2);
        data = MemoryUtil.nmemReallocChecked(data, (long) capacity * SECTION_BYTES);
    }

    /**
     * The table as the shaders walk it, by y, then x, then z. A layer is its first coordinate, its length, and
     * for each coordinate where the next layer starts, or in the last layer the section's place plus one; zero
     * is nothing there. The level's comes first, each scene's after it, and an empty one last.
     */
    private int[] flatten(Source source) {
        sceneStarts.clear();
        sceneStarts.defaultReturnValue(0);
        if (places.isEmpty()) return EMPTY;
        SortedMap<Integer, SortedMap<Integer, SortedMap<Integer, SortedMap<Integer, Integer>>>> byScene =
                new TreeMap<>();
        // the level's is where the shaders start, with or without sections of its own
        byScene.put(0, new TreeMap<>());
        for (Long2IntMap.Entry entry : places.long2IntEntrySet()) {
            int x = SectionPos.x(entry.getLongKey());
            int z = SectionPos.z(entry.getLongKey());
            Scene scene = source.scene(x, z);
            byScene.computeIfAbsent(scene == null ? 0 : scene.id, id -> new TreeMap<>())
                    .computeIfAbsent(SectionPos.y(entry.getLongKey()), y -> new TreeMap<>())
                    .computeIfAbsent(scene == null ? x : x - scene.x, column -> new TreeMap<>())
                    .put(scene == null ? z : z - scene.z, entry.getIntValue() + 1);
        }
        IntArrayList out = new IntArrayList();
        byScene.forEach((id, byY) -> {
            sceneStarts.put(id.intValue(), out.size());
            if (byY.isEmpty()) out.addElements(out.size(), EMPTY);
            else layer(out, byY);
        });
        sceneStarts.defaultReturnValue(out.size());
        out.addElements(out.size(), EMPTY);
        return out.toIntArray();
    }

    /** Writes a layer and, after it, the layers its entries point at. */
    @SuppressWarnings("unchecked")
    private static void layer(IntArrayList out, SortedMap<Integer, ?> entries) {
        int first = entries.firstKey();
        int slots = out.size() + 2;
        out.add(first);
        out.add(entries.lastKey() - first + 1);
        out.size(slots + entries.lastKey() - first + 1);
        entries.forEach((coordinate, entry) -> {
            if (entry instanceof Integer place) {
                out.set(slots + coordinate - first, place.intValue());
            } else {
                out.set(slots + coordinate - first, out.size());
                layer(out, (SortedMap<Integer, ?>) entry);
            }
        });
    }

    int[] table() {
        return table;
    }

    /** Where in the table the shaders start for {@code scene}; an empty layer when it has no sections. */
    int start(int scene) {
        return sceneStarts.get(scene);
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
