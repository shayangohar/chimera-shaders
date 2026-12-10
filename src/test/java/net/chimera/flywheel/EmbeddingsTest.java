// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.chimera.flywheel.Fixtures.Dot;
import net.chimera.flywheel.Fixtures.DotType;
import net.minecraft.core.Vec3i;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

/** Embeddings write the transforms their instances draw with, nested ones through their parents. */
final class EmbeddingsTest {
    private final Instancers instancers = new Instancers();
    private final Embeddings embeddings = new Embeddings(instancers);

    @AfterEach
    void free() {
        embeddings.delete();
        instancers.delete();
    }

    private float matrix(Embedding embedding, int index) {
        long at = embeddings.matrices() + (long) embedding.matrixIndex * Embeddings.MATRIX_BYTES;
        return MemoryUtil.memGetFloat(at + index * 4L);
    }

    @Test
    void aNestedEmbeddingMovesWithItsParent() {
        Embedding ship = embeddings.create(Vec3i.ZERO, null);
        Embedding turret = (Embedding) ship.createEmbedding(Vec3i.ZERO);
        // a quarter turn about y, then 10 along x: the turret's own offset must turn with the ship
        Matrix4f turn = new Matrix4f().translation(10, 0, 0).rotateY((float) Math.PI / 2);
        ship.transforms(turn, new Matrix3f().rotateY((float) Math.PI / 2));
        turret.transforms(new Matrix4f().translation(0, 5, 3), new Matrix3f().scaling(2));
        embeddings.flush();

        assertEquals(10, matrix(ship, 12), 1e-5F, "the pose's translation column");
        assertEquals(13, matrix(turret, 12), 1e-5F, "3 along the ship's z is 3 along the level's x");
        assertEquals(5, matrix(turret, 13), 1e-5F);
        assertEquals(0, matrix(turret, 14), 1e-5F);
        assertEquals(-2, matrix(turret, 18), 1e-5F, "the normal matrix composes the same way");
        assertEquals(0, matrix(turret, 19), "each of its columns is padded to four floats");
        assertEquals(2, matrix(turret, 21), 1e-5F);
        assertEquals(2, matrix(turret, 24), 1e-5F);
    }

    @Test
    void aDeletedEmbeddingsSlotIsReused() {
        Embedding first = embeddings.create(Vec3i.ZERO, null);
        Embedding second = embeddings.create(Vec3i.ZERO, null);
        assertEquals(1, first.matrixIndex, "slot 0 means no embedding");
        assertEquals(2, second.matrixIndex);
        embeddings.flush();
        assertEquals(3L * Embeddings.MATRIX_BYTES, embeddings.matrixBytes());
        embeddings.create(Vec3i.ZERO, null).delete();
        assertEquals(3L * Embeddings.MATRIX_BYTES, embeddings.matrixBytes(), "no matrix until the next flush");

        first.delete();
        embeddings.flush();
        assertEquals(3, embeddings.create(Vec3i.ZERO, null).matrixIndex, "the one deleted before it had a matrix");
        assertEquals(1, embeddings.create(Vec3i.ZERO, null).matrixIndex);
        assertEquals(4, embeddings.create(Vec3i.ZERO, null).matrixIndex);
    }

    @Test
    void theBlockIsIdleWithoutEmbeddings() {
        assertFalse(embeddings.any());
        Embedding only = embeddings.create(Vec3i.ZERO, null);
        assertTrue(embeddings.any());
        only.delete();
        embeddings.flush();
        assertFalse(embeddings.any());
    }

    @Test
    void anEmbeddingsInstancersDrawInIt() {
        Embedding ship = embeddings.create(new Vec3i(1, 2, 3), null);
        assertEquals(new Vec3i(1, 2, 3), ship.renderOrigin());
        DotType type = new DotType(4);
        var model = Fixtures.model(Fixtures.mesh(0, 4));
        var inside = ship.instancerProvider().instancer(type, model, 0);
        PackedInstancer<Dot> outside = instancers.instancer(Fixtures.key(type, model, 0));
        assertSame(ship, ((PackedInstancer<Dot>) inside).key.embedding());
        assertTrue(inside != outside, "the same model in the level is another instancer");
    }
}
