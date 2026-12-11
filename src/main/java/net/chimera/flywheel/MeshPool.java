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
    private static final int FLYWHEEL_BYTES = (int) FullVertexView.STRIDE;
    private static final int TEXTURE_OFFSET = 16;
    /** Flywheel's vertex, then its quad's texture centre, which a shader pack reads as mc_midTexCoord. */
    static final int VERTEX_BYTES = FLYWHEEL_BYTES + 2 * Float.BYTES;
    /** The layout pipelines read the pool's vertices with. */
    static final VertexFormat FORMAT = withTextureCentre(DefaultVertexFormat.NEW_ENTITY);

    private final Map<Mesh, Entry> entries = new LinkedHashMap<>();
    /** The most indices any mesh needs of each sequence, and where each sequence starts. */
    private final Reference2IntMap<IndexSequence> indexCounts = new Reference2IntOpenHashMap<>();
    private final Reference2IntMap<IndexSequence> firstIndices = new Reference2IntOpenHashMap<>();
    private final FullVertexView view = new FullVertexView();
    private final Block vertices = new Block();
    private final Block indices = new Block();
    /** A mesh as Flywheel writes it, before {@link #widen}. */
    private final Block written = new Block();
    private boolean verticesStale;
    private boolean indicesStale;
    private long version;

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

    /** Repacks after meshes came or went. */
    void flush() {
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
                    entry.mesh.indexSequence() == QuadIndexSequence.INSTANCE);
            base += count;
        }
    }

    /**
     * Copies {@code count} of Flywheel's vertices from {@code from} to {@code to}, each followed by its quad's
     * texture centre; outside a mesh of {@code quads}, a vertex's own texture coordinate.
     */
    static void widen(long from, long to, int count, boolean quads) {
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
    }

    private static VertexFormat withTextureCentre(VertexFormat flywheel) {
        VertexFormat.Builder builder = VertexFormat.builder();
        int elementBytes = 0;
        for (int index = 0; index < flywheel.getElements().size(); index++) {
            VertexFormatElement element = flywheel.getElements().get(index);
            builder.add(flywheel.getElementAttributeNames().get(index), element);
            elementBytes += element.byteSize();
        }
        builder.padding(flywheel.getVertexSize() - elementBytes);
        return builder.add("ChimeraTextureCentre", textureCentre()).build();
    }

    /** Two floats, as a texture coordinate, on the first element id nothing else has taken. */
    private static VertexFormatElement textureCentre() {
        for (int id = 20; id < VertexFormatElement.MAX_COUNT; id++) {
            if (VertexFormatElement.byId(id) == null) {
                return VertexFormatElement.register(id, 0, VertexFormatElement.Type.FLOAT,
                        VertexFormatElement.Usage.UV, 2);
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
