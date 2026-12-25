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
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.chimera.render.vertex.ChimeraEntityVertexData;
import net.chimera.render.vertex.ChimeraExtVertexBuilder;
import org.lwjgl.system.MemoryUtil;

/** Every mesh in use, and some no longer, packed into one block of vertices and one of indices. Render thread only. */
final class MeshPool {
    /** Position, colour, texture, overlay, light and normal, as Flywheel's FullVertexView writes them. */
    static final int FLYWHEEL_BYTES = (int) FullVertexView.STRIDE;
    private static final int COLOUR_OFFSET = 12;
    private static final int NORMAL_OFFSET = 32;
    /** The normal's spare byte: 127 on a quad no wider than a block, which is lit at its corners. */
    static final int NARROW_OFFSET = NORMAL_OFFSET + 3;
    /** A block, and what a model's rounding adds. */
    private static final float NARROW = 1.001F;
    private static final int BLOCK_OFFSET = FLYWHEEL_BYTES + 2 * Float.BYTES;
    static final int TANGENT_OFFSET = BLOCK_OFFSET + 2 * Integer.BYTES;
    static final int SEPARATE_AO_OFFSET = TANGENT_OFFSET + Integer.BYTES;
    /**
     * Flywheel's vertex, then what a shader pack reads beside it: the quad's texture centre (mc_midTexCoord), its
     * block's id (mc_Entity), Iris's at_midBlock bytes, the signed tangent and the separateAo colour.
     */
    static final int VERTEX_BYTES = SEPARATE_AO_OFFSET + Integer.BYTES;
    /** The layout pipelines read the pool's vertices with. */
    static final VertexFormat FORMAT = withPackData(DefaultVertexFormat.NEW_ENTITY);

    private final Map<Mesh, Entry> entries = new LinkedHashMap<>();
    /** Those still to be packed. */
    private final List<Entry> added = new ArrayList<>();
    /** How many vertices are packed. */
    private int packed;
    /** The most indices any mesh needs of each sequence, and where each sequence starts. */
    private final Reference2IntMap<IndexSequence> indexCounts = new Reference2IntOpenHashMap<>();
    private final Reference2IntMap<IndexSequence> firstIndices = new Reference2IntOpenHashMap<>();
    private final FullVertexView view = new FullVertexView();
    private final float[] face = new float[3];
    private final Block vertices = new Block();
    private final Block indices = new Block();
    /** A mesh as Flywheel writes it, before {@link #widen}. */
    private final Block written = new Block();
    private final BlockIds ids;
    /** The ids the packed vertices carry. */
    private Object idsVersion;
    private boolean indicesStale;
    private int vertexLayout;
    private int indexLayout;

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
            added.add(entry);
            if (mesh.indexCount() > indexCounts.getInt(mesh.indexSequence())) {
                indexCounts.put(mesh.indexSequence(), mesh.indexCount());
                indicesStale = true;
            }
        }
        entry.references++;
        return entry;
    }

    /** A mesh nothing holds keeps its place until a repack, as a chest's lid comes and goes. */
    void release(Entry entry) {
        entry.references--;
    }

    /** Packs new meshes after the others, or all again once more is let go than held or a pack's block ids changed. */
    void flush() {
        Object current = ids.version();
        if (current != idsVersion || !added.isEmpty() && mostlyReleased()) {
            idsVersion = current;
            repack();
        } else if (!added.isEmpty()) {
            pack(added);
        }
        added.clear();
        if (indicesStale) packIndices();
        indicesStale = false;
    }

    private boolean mostlyReleased() {
        long held = 0;
        long released = 0;
        for (Entry entry : entries.values()) {
            if (entry.references > 0) held += entry.mesh.vertexCount();
            else released += entry.mesh.vertexCount();
        }
        return released > held;
    }

    private void repack() {
        entries.values().removeIf(entry -> {
            if (entry.references > 0) return false;
            entry.baseVertex = -1;
            return true;
        });
        vertexLayout++;
        packed = 0;
        pack(entries.values());
    }

    /** Packs {@code some} after what is packed already. */
    private void pack(Collection<Entry> some) {
        long all = packed;
        int largest = 0;
        for (Entry entry : some) {
            all += entry.mesh.vertexCount();
            largest = Math.max(largest, entry.mesh.vertexCount());
        }
        vertices.resize(all * VERTEX_BYTES);
        written.resize((long) largest * FLYWHEEL_BYTES);
        for (Entry entry : some) {
            int count = entry.mesh.vertexCount();
            entry.baseVertex = packed;
            view.ptr(written.address);
            view.vertexCount(count);
            entry.mesh.write(view);
            long to = vertices.address + (long) packed * VERTEX_BYTES;
            widen(view, to, entry.mesh.indexSequence() == QuadIndexSequence.INSTANCE);
            writeBlocks(written.address, to, count, BakedBlocks.of(entry.mesh), ids);
            packed += count;
        }
    }

    /** Copies the vertices with their quad's texture centre and tangent. Other meshes keep each corner's UV. */
    void widen(FullVertexView from, long to, boolean quads) {
        int corners = quads ? 4 : 1;
        int count = from.vertexCount();
        for (int first = 0; first < count; first += corners) {
            int last = Math.min(first + corners, count);
            float u = 0;
            float v = 0;
            int distinct = 0;
            for (int vertex = first; vertex < last; vertex++) {
                // a triangle stored as a quad repeats a corner, which would pull the centre to it
                if (repeated(from, first, vertex)) continue;
                u += from.u(vertex);
                v += from.v(vertex);
                distinct++;
            }
            boolean quad = last - first == 4 && faceNormal(from, first);
            int normal = quad ? ChimeraEntityVertexData.pack(face[0], face[1], face[2], 0) : 0;
            int tangent = quad ? tangent(from, first) : 0;
            byte narrow = (byte) (last - first == 4 && narrow(from, first) ? 127 : 0);
            for (int vertex = first; vertex < last; vertex++) {
                long target = to + (long) vertex * VERTEX_BYTES;
                MemoryUtil.memCopy(from.ptr() + (long) vertex * FLYWHEEL_BYTES, target, FLYWHEEL_BYTES);
                // keep smooth normals, filling only a missing one
                if (quad && (MemoryUtil.memGetInt(target + NORMAL_OFFSET) & 0xFFFFFF) == 0) {
                    MemoryUtil.memPutInt(target + NORMAL_OFFSET, normal);
                }
                MemoryUtil.memPutByte(target + NARROW_OFFSET, narrow);
                MemoryUtil.memPutFloat(target + FLYWHEEL_BYTES, u / distinct);
                MemoryUtil.memPutFloat(target + FLYWHEEL_BYTES + 4, v / distinct);
                int packed = quad ? tangent : ChimeraEntityVertexData.fallbackTangent(
                        from.normalX(vertex), from.normalY(vertex), from.normalZ(vertex));
                MemoryUtil.memPutInt(target + TANGENT_OFFSET, packed);
            }
        }
    }

    /** Whether the quad spans at most a block along each axis, before its instance places it. */
    private static boolean narrow(FullVertexView from, int first) {
        for (int corner = first + 1; corner < first + 4; corner++) {
            for (int other = first; other < corner; other++) {
                if (Math.abs(from.x(corner) - from.x(other)) > NARROW
                        || Math.abs(from.y(corner) - from.y(other)) > NARROW
                        || Math.abs(from.z(corner) - from.z(other)) > NARROW) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Whether a corner of the quad before {@code vertex} has its UV. */
    private static boolean repeated(FullVertexView from, int first, int vertex) {
        for (int earlier = first; earlier < vertex; earlier++) {
            if (from.u(earlier) == from.u(vertex) && from.v(earlier) == from.v(vertex)) return true;
        }
        return false;
    }

    private boolean faceNormal(FullVertexView v, int i) {
        return ChimeraEntityVertexData.faceNormal(face, v.x(i), v.y(i), v.z(i),
                v.x(i + 1), v.y(i + 1), v.z(i + 1), v.x(i + 2), v.y(i + 2), v.z(i + 2),
                v.x(i + 3), v.y(i + 3), v.z(i + 3));
    }

    /** The first triangle sets the direction of increasing U and the sign of V, as for placed blocks. */
    private int tangent(FullVertexView v, int i) {
        return ChimeraEntityVertexData.tangent(face[0], face[1], face[2], false,
                v.x(i), v.y(i), v.z(i), v.u(i), v.v(i),
                v.x(i + 1), v.y(i + 1), v.z(i + 1), v.u(i + 1), v.v(i + 1),
                v.x(i + 2), v.y(i + 2), v.z(i + 2), v.u(i + 2), v.v(i + 2));
    }

    /**
     * Writes the block id, at_midBlock and separateAo colour. Without a bake, keep the vertex RGB at full light.
     */
    static void writeBlocks(long from, long to, int count, BakedBlocks.Runs blocks, BlockIds ids) {
        BakedBlocks.Runs runs = blocks != null ? blocks
                : new BakedBlocks.Runs(new int[] {count}, new int[] {BakedBlocks.NONE}, new float[3], null);
        int start = 0;
        for (int run = 0; run < runs.ends().length; run++) {
            int end = runs.ends()[run];
            int block = runs.blocks()[run];
            boolean none = block == BakedBlocks.NONE;
            int id = none ? -1 : ids.id(block);
            int emission = none ? 0 : ids.emission(block);
            float[] centres = runs.centres();
            for (int vertex = start; vertex < end; vertex++) {
                long position = from + (long) vertex * FLYWHEEL_BYTES;
                long target = to + (long) vertex * VERTEX_BYTES;
                MemoryUtil.memPutInt(target + SEPARATE_AO_OFFSET, runs.separateAo() == null
                        ? MemoryUtil.memGetInt(position + COLOUR_OFFSET) | 0xFF000000 : runs.separateAo()[vertex]);
                MemoryUtil.memPutInt(target + BLOCK_OFFSET, id);
                MemoryUtil.memPutInt(target + BLOCK_OFFSET + 4, none ? 0
                        : ChimeraExtVertexBuilder.packMidBlock(
                                centres[run * 3] - MemoryUtil.memGetFloat(position),
                                centres[run * 3 + 1] - MemoryUtil.memGetFloat(position + 4),
                                centres[run * 3 + 2] - MemoryUtil.memGetFloat(position + 8), emission));
            }
            start = end;
        }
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
        // VulkanMod reads the texture centre as a UV and the packed words as ints
        return builder.add("ChimeraTextureCentre", element(VertexFormatElement.Type.FLOAT,
                        VertexFormatElement.Usage.UV, 2))
                .add("ChimeraBlock", element(VertexFormatElement.Type.INT, VertexFormatElement.Usage.GENERIC, 1))
                .add("ChimeraMidBlock", element(VertexFormatElement.Type.INT, VertexFormatElement.Usage.GENERIC, 1))
                .add("ChimeraTangent", element(VertexFormatElement.Type.INT, VertexFormatElement.Usage.GENERIC, 1))
                .add("ChimeraSeparateAo", element(VertexFormatElement.Type.INT, VertexFormatElement.Usage.GENERIC, 1))
                .build();
    }

    /** An element on the first id nothing else has taken. */
    private static VertexFormatElement element(VertexFormatElement.Type type, VertexFormatElement.Usage usage,
                                               int count) {
        for (int id = 20; id < VertexFormatElement.MAX_COUNT; id++) {
            if (VertexFormatElement.byId(id) == null) return VertexFormatElement.register(id, 0, type, usage, count);
        }
        throw new IllegalStateException("every vertex element id is taken");
    }

    private void packIndices() {
        indexLayout++;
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

    /** Changes when packed vertices do; new ones alone only add to them. */
    int vertexLayout() {
        return vertexLayout;
    }

    /** Changes when the indices do. */
    int indexLayout() {
        return indexLayout;
    }

    void delete() {
        vertices.resize(0);
        indices.resize(0);
        written.resize(0);
        entries.clear();
        added.clear();
        packed = 0;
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
