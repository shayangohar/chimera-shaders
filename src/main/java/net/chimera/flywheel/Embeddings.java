// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's EnvironmentStorage and CpuArena, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

package net.chimera.flywheel;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.Vec3i;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;

/** The live embeddings and the block of matrices the shaders read their transforms from. */
final class Embeddings {
    /** A mat4 pose, then a mat3 normal matrix in three padded columns. */
    static final int MATRIX_BYTES = (16 + 12) * Float.BYTES;

    final Instancers instancers;
    private final List<Embedding> live = new ArrayList<>();
    private final IntArrayList freed = new IntArrayList();
    private final Matrix4f pose = new Matrix4f();
    private final Matrix3f normal = new Matrix3f();
    // slot 0 is never handed out
    private int slots = 1;
    /** The slots the block held at the last flush; an embedding made since has no matrix yet. */
    private int flushed;
    private long matrices;
    private int capacity;

    Embeddings(Instancers instancers) {
        this.instancers = instancers;
    }

    /** Any thread may create one. */
    synchronized Embedding create(Vec3i renderOrigin, Embedding parent) {
        int slot = freed.isEmpty() ? slots++ : freed.removeInt(freed.size() - 1);
        Embedding embedding = new Embedding(this, renderOrigin, parent, slot);
        live.add(embedding);
        return embedding;
    }

    /** Drops deleted embeddings and writes every other one's composed transform; once a frame, render thread. */
    synchronized void flush() {
        live.removeIf(embedding -> {
            if (embedding.deleted()) freed.add(embedding.matrixIndex);
            return embedding.deleted();
        });
        if (slots > capacity) grow();
        flushed = slots;
        for (Embedding embedding : live) {
            embedding.compose(pose, normal);
            long at = matrices + (long) embedding.matrixIndex * MATRIX_BYTES;
            pose.getToAddress(at);
            putPadded(at + 16 * Float.BYTES, normal);
        }
    }

    private void grow() {
        int room = Math.max(slots, Math.max(32, capacity * 2));
        matrices = MemoryUtil.nmemReallocChecked(matrices, (long) room * MATRIX_BYTES);
        MemoryUtil.memSet(matrices + (long) capacity * MATRIX_BYTES, 0, (long) (room - capacity) * MATRIX_BYTES);
        capacity = room;
    }

    private static void putPadded(long at, Matrix3f matrix) {
        MemoryUtil.memPutFloat(at, matrix.m00());
        MemoryUtil.memPutFloat(at + 4, matrix.m01());
        MemoryUtil.memPutFloat(at + 8, matrix.m02());
        MemoryUtil.memPutFloat(at + 16, matrix.m10());
        MemoryUtil.memPutFloat(at + 20, matrix.m11());
        MemoryUtil.memPutFloat(at + 24, matrix.m12());
        MemoryUtil.memPutFloat(at + 32, matrix.m20());
        MemoryUtil.memPutFloat(at + 36, matrix.m21());
        MemoryUtil.memPutFloat(at + 40, matrix.m22());
    }

    /** The matrices as of the last flush, {@link #MATRIX_BYTES} apart, indexed by {@link Embedding#matrixIndex}. */
    long matrices() {
        return matrices;
    }

    /** How many bytes of the block held slots that had been handed out by the last flush. */
    long matrixBytes() {
        return (long) flushed * MATRIX_BYTES;
    }

    /** Whether any embedding is alive, so the block changes this frame. */
    synchronized boolean any() {
        return !live.isEmpty();
    }

    synchronized void delete() {
        MemoryUtil.nmemFree(matrices);
        matrices = 0;
        capacity = 0;
        flushed = 0;
        live.clear();
    }
}
