// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's EnvironmentStorage and CpuArena, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

package net.chimera.flywheel;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.ArrayList;
import java.util.List;
import net.chimera.sable.SableMod;
import net.minecraft.core.Vec3i;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;

/** The live embeddings and the block of matrices the shaders read their transforms from. */
final class Embeddings {
    /** _ChimeraEmbedding: a mat4 pose, a mat3 normal matrix and three rows of the light's in vec4s, and two values. */
    static final int MATRIX_BYTES = (16 + 12 + 12 + 4) * Float.BYTES;

    /** In blocks: more than a position loses on its way to the level's space and back, and too little to see. */
    private static final float LIGHT_BIAS = 1e-4F;

    final Instancers instancers;
    private final List<Embedding> live = new ArrayList<>();
    private final IntArrayList freed = new IntArrayList();
    private final Matrix4f pose = new Matrix4f();
    private final Matrix3f normal = new Matrix3f();
    private final Matrix4f toLight = new Matrix4f();
    // slot 0 is never handed out
    private int slots = 1;
    /** The slots the block held at the last flush; an embedding made since has no matrix yet. */
    private int flushed;
    /** Where last frame's matrices start when the flush kept them, in matrices; otherwise 0. */
    private int previousOffset;
    private long matrices;
    private int capacity;

    Embeddings(Instancers instancers) {
        this.instancers = instancers;
    }

    /** Any thread may create one. */
    synchronized Embedding create(Vec3i renderOrigin, Embedding parent, VisualOwner visual) {
        int slot = freed.isEmpty() ? slots++ : freed.removeInt(freed.size() - 1);
        Embedding embedding = SableMod.supported() ? ShipEmbedding.create(this, renderOrigin, parent, slot, visual)
                : new Embedding(this, renderOrigin, parent, slot, visual);
        live.add(embedding);
        return embedding;
    }

    /**
     * Drops deleted embeddings and writes every other one's composed transform and where {@code sections} has its
     * light, after a copy of last frame's when {@code motion}; once a frame, render thread.
     */
    synchronized void flush(boolean motion, LightSections sections) {
        live.removeIf(embedding -> {
            if (embedding.deleted()) freed.add(embedding.matrixIndex);
            return embedding.deleted();
        });
        previousOffset = motion ? slots : 0;
        if (slots + previousOffset > capacity) grow(slots + previousOffset);
        if (motion && flushed != 0) {
            // keep the last composed transforms, including the motion of any parent embeddings
            MemoryUtil.memCopy(matrices, matrices + (long) slots * MATRIX_BYTES, (long) flushed * MATRIX_BYTES);
        }
        flushed = slots;
        for (Embedding embedding : live) {
            embedding.compose(pose, normal);
            long at = matrices + (long) embedding.matrixIndex * MATRIX_BYTES;
            pose.getToAddress(at);
            putPadded(at + 16 * Float.BYTES, normal);
            putLight(at + 28 * Float.BYTES, embedding.light(), sections);
        }
    }

    /** Every embedding goes: Flywheel is about to make its visuals again, and Sable drops its ships' unsaid. */
    synchronized void clear() {
        live.forEach(Embedding::delete);
    }

    private void grow(int needed) {
        int room = Math.max(needed, Math.max(32, capacity * 2));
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

    /** Writes the transform from the level's space to {@code light}'s, once {@link #pose} is composed. */
    private void putLight(long at, Embedding.Light light, LightSections sections) {
        if (light == null) {
            toLight.identity();
        } else {
            // a corner on the ship's grid must not fall into the block before it
            light.space().mul(pose.invert(toLight), toLight).translateLocal(LIGHT_BIAS, LIGHT_BIAS, LIGHT_BIAS);
        }
        for (int row = 0; row < 3; row++) {
            for (int column = 0; column < 4; column++) {
                MemoryUtil.memPutFloat(at + (row * 4 + column) * Float.BYTES, toLight.get(column, row));
            }
        }
        MemoryUtil.memPutInt(at + 48, light == null ? 0 : sections.start(light.scene()));
        MemoryUtil.memPutFloat(at + 52, light == null ? 1 : light.sky());
    }

    /** The matrices as of the last flush, {@link #MATRIX_BYTES} apart, indexed by {@link Embedding#matrixIndex}. */
    long matrices() {
        return matrices;
    }

    /** The bytes of the block in use as of the last flush. */
    long matrixBytes() {
        return (long) (flushed + previousOffset) * MATRIX_BYTES;
    }

    /** Where last frame's matrices start, in matrices; 0 when this frame kept none. */
    int previousOffset() {
        return previousOffset;
    }

    synchronized void delete() {
        MemoryUtil.nmemFree(matrices);
        matrices = 0;
        capacity = 0;
        flushed = 0;
        previousOffset = 0;
        live.clear();
    }
}
