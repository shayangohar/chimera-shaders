// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's MeshPool and IndexPool, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

package net.chimera.flywheel;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import dev.engine_room.flywheel.api.model.IndexSequence;
import dev.engine_room.flywheel.api.model.Mesh;
import dev.engine_room.flywheel.lib.model.QuadIndexSequence;
import dev.engine_room.flywheel.lib.vertex.FullVertexView;
import it.unimi.dsi.fastutil.objects.Reference2IntMap;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import org.lwjgl.system.MemoryUtil;

/** Every mesh in use, packed into one block of vertices and one of indices. Render thread only. */
final class MeshPool {
    /** Position, colour, texture, overlay, light and normal, as Flywheel's FullVertexView writes them. */
    static final int FLYWHEEL_BYTES = (int) FullVertexView.STRIDE;
    private static final int TEXTURE_OFFSET = 16;
    private static final int BLOCK_OFFSET = FLYWHEEL_BYTES + 2 * Float.BYTES;
    /**
     * Flywheel's vertex, then what a shader pack reads beside it: the quad's texture centre (mc_midTexCoord), its
     * block's id (mc_Entity) as two shorts, and Iris's at_midBlock bytes as two unsigned shorts.
     */
    static final int VERTEX_BYTES = BLOCK_OFFSET + 2 * Integer.BYTES;
    /** The layout pipelines read the pool's vertices with. */
    static final VertexFormat FORMAT = withPackData(DefaultVertexFormat.NEW_ENTITY);

    private final Map<Mesh, Entry> entries = new LinkedHashMap<>();
    /** The most indices any mesh needs of each sequence, and where each sequence starts. */
    private final Reference2IntMap<IndexSequence> indexCounts = new Reference2IntOpenHashMap<>();
    private final Reference2IntMap<IndexSequence> firstIndices = new Reference2IntOpenHashMap<>();
    private final FullVertexView view = new FullVertexView();
    private final Block vertices = new Block();
    private final Block indices = new Block();
    /** A mesh as Flywheel writes it, before {@link #widen}. */
    private final Block written = new Block();
    private final BlockIds ids;
    /** The ids the packed vertices carry. */
    private Object idsVersion;
    private boolean verticesStale;
    private boolean indicesStale;
    private long version;

    MeshPool() {
        this(BlockIds.PACK);
    }

    MeshPool(BlockIds ids) {
        this.ids = ids;
    }

    /** A mesh's place in the pool, shared by every draw of it. */
    final class Entry {
        final Mesh mesh;
        private int baseVertex = -1;
        private int references;

        private Entry(Mesh mesh) {
            this.mesh = mesh;
        }

        /** The mesh's first vertex in the pool; -1 until the pool has packed it. */
        int baseVertex() {
            return baseVertex;
        }

        int firstIndex() {
            return firstIndices.getInt(mesh.indexSequence());
        }

        boolean drawable() {
            return baseVertex >= 0 && mesh.vertexCount() > 0 && mesh.indexCount() > 0;
        }
    }

    /** The mesh's entry, held until {@link #release}. */
    Entry acquire(Mesh mesh) {
        Entry entry = entries.get(mesh);
        if (entry == null) {
            entry = new Entry(mesh);
            entries.put(mesh, entry);
            verticesStale = true;
            if (mesh.indexCount() > indexCounts.getInt(mesh.indexSequence())) {
                indexCounts.put(mesh.indexSequence(), mesh.indexCount());
                indicesStale = true;
            }
        }
        entry.references++;
        return entry;
    }

    void release(Entry entry) {
        if (--entry.references > 0) return;
        entries.remove(entry.mesh);
        entry.baseVertex = -1;
        verticesStale = true;
    }

    /** Repacks after meshes came or went, or a pack's block ids changed. */
    void flush() {
        Object current = ids.version();
        if (current != idsVersion) {
            idsVersion = current;
            verticesStale = true;
        }
        if (!verticesStale && !indicesStale) return;
        if (indicesStale) packIndices();
        if (verticesStale) packVertices();
        verticesStale = false;
        indicesStale = false;
        version++;
    }

    private void packVertices() {
        long bytes = 0;
        int largest = 0;
        for (Entry entry : entries.values()) {
            bytes += (long) entry.mesh.vertexCount() * VERTEX_BYTES;
            largest = Math.max(largest, entry.mesh.vertexCount());
        }
        vertices.resize(bytes);
        written.resize((long) largest * FLYWHEEL_BYTES);
        int base = 0;
        for (Entry entry : entries.values()) {
            int count = entry.mesh.vertexCount();
            entry.baseVertex = base;
            view.ptr(written.address);
            view.vertexCount(count);
            entry.mesh.write(view);
            widen(written.address, vertices.address + (long) base * VERTEX_BYTES, count,
                    entry.mesh.indexSequence() == QuadIndexSequence.INSTANCE, BakedBlocks.of(entry.mesh), ids);
            base += count;
        }
    }

    /**
     * Copies {@code count} of Flywheel's vertices from {@code from} to {@code to}, each followed by its quad's
     * texture centre (outside a mesh of {@code quads}, its own texture coordinate) and its block from {@code blocks},
     * if any.
     */
    static void widen(long from, long to, int count, boolean quads, BakedBlocks.Runs blocks, BlockIds ids) {
        int corners = quads ? 4 : 1;
        for (int first = 0; first < count; first += corners) {
            int last = Math.min(first + corners, count);
            float u = 0;
            float v = 0;
            for (int vertex = first; vertex < last; vertex++) {
                long at = from + (long) vertex * FLYWHEEL_BYTES;
                u += MemoryUtil.memGetFloat(at + TEXTURE_OFFSET);
                v += MemoryUtil.memGetFloat(at + TEXTURE_OFFSET + 4);
            }
            for (int vertex = first; vertex < last; vertex++) {
                long target = to + (long) vertex * VERTEX_BYTES;
                MemoryUtil.memCopy(from + (long) vertex * FLYWHEEL_BYTES, target, FLYWHEEL_BYTES);
                MemoryUtil.memPutFloat(target + FLYWHEEL_BYTES, u / (last - first));
                MemoryUtil.memPutFloat(target + FLYWHEEL_BYTES + 4, v / (last - first));
            }
        }
        writeBlocks(from, to, count, blocks, ids);
    }

    /** Each vertex's block id and at_midBlock: -1 and nothing without a block, as Iris gives an unknown one. */
    private static void writeBlocks(long from, long to, int count, BakedBlocks.Runs blocks, BlockIds ids) {
        int run = 0;
        for (int vertex = 0; vertex < count; vertex++) {
            while (blocks != null && run < blocks.ends().length && vertex >= blocks.ends()[run]) run++;
            int block = blocks == null || run >= blocks.ends().length ? BakedBlocks.NONE : blocks.blocks()[run];
            boolean none = block == BakedBlocks.NONE;
            long target = to + (long) vertex * VERTEX_BYTES + BLOCK_OFFSET;
            MemoryUtil.memPutShort(target, (short) (none ? -1 : ids.id(block)));
            MemoryUtil.memPutShort(target + 2, (short) 0);
            MemoryUtil.memPutInt(target + 4, none ? 0
                    : midBlock(from + (long) vertex * FLYWHEEL_BYTES, blocks.centres(), run, ids.emission(block)));
        }
    }

    /** Iris's at_midBlock: the way to the block's centre in 1/64 blocks, a signed byte each, then the emission. */
    private static int midBlock(long position, float[] centres, int run, int emission) {
        int packed = (emission & 0xFF) << 24;
        for (int axis = 0; axis < 3; axis++) {
            float offset = (centres[run * 3 + axis] - MemoryUtil.memGetFloat(position + axis * 4L)) * 64.0F;
            int toCentre = Math.max(-128, Math.min(127, Math.round(offset)));
            packed |= (toCentre & 0xFF) << (axis * 8);
        }
        return packed;
    }

    private static VertexFormat withPackData(VertexFormat flywheel) {
        VertexFormat.Builder builder = VertexFormat.builder();
        int elementBytes = 0;
        for (int index = 0; index < flywheel.getElements().size(); index++) {
            VertexFormatElement element = flywheel.getElements().get(index);
            builder.add(flywheel.getElementAttributeNames().get(index), element);
            elementBytes += element.byteSize();
        }
        builder.padding(flywheel.getVertexSize() - elementBytes);
        // as texture coordinates, the elements VulkanMod's pipelines take beside the game's own
        return builder.add("ChimeraTextureCentre", element(VertexFormatElement.Type.FLOAT))
                .add("ChimeraBlock", element(VertexFormatElement.Type.SHORT))
                .add("ChimeraMidBlock", element(VertexFormatElement.Type.USHORT))
                .build();
    }

    /** Two of {@code type}, as a texture coordinate, on the first element id nothing else has taken. */
    private static VertexFormatElement element(VertexFormatElement.Type type) {
        for (int id = 20; id < VertexFormatElement.MAX_COUNT; id++) {
            if (VertexFormatElement.byId(id) == null) {
                return VertexFormatElement.register(id, 0, type, VertexFormatElement.Usage.UV, 2);
            }
        }
        throw new IllegalStateException("every vertex element id is taken");
    }

    private void packIndices() {
        long count = 0;
        for (int needed : indexCounts.values()) count += needed;
        indices.resize(count * Integer.BYTES);
        firstIndices.clear();
        int first = 0;
        for (Reference2IntMap.Entry<IndexSequence> sequence : indexCounts.reference2IntEntrySet()) {
            firstIndices.put(sequence.getKey(), first);
            sequence.getKey().fill(indices.address + (long) first * Integer.BYTES, sequence.getIntValue());
            first += sequence.getIntValue();
        }
    }

    long vertexData() {
        return vertices.address;
    }

    long vertexBytes() {
        return vertices.bytes;
    }

    /** 32-bit indices. */
    long indexData() {
        return indices.address;
    }

    long indexBytes() {
        return indices.bytes;
    }

    /** Changes whenever the packed vertices or indices do. */
    long version() {
        return version;
    }

    void delete() {
        vertices.resize(0);
        indices.resize(0);
        written.resize(0);
        entries.clear();
        indexCounts.clear();
        firstIndices.clear();
    }

    /** Native memory that is exactly as large as its contents. */
    private static final class Block {
        long address;
        long bytes;

        void resize(long size) {
            if (size == 0) {
                MemoryUtil.nmemFree(address);
                address = 0;
            } else {
                address = MemoryUtil.nmemReallocChecked(address, size);
            }
            bytes = size;
        }
    }
}
