// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.chimera.flywheel.Fixtures.Dot;
import net.chimera.flywheel.Fixtures.DotType;
import net.minecraft.core.SectionPos;
import net.minecraft.core.Vec3i;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

/** Embeddings write the transforms their instances draw with, nested ones through their parents. */
final class EmbeddingsTest {
    private final Instancers instancers = new Instancers();
    private final Embeddings embeddings = new Embeddings(instancers);
    private final LightSections light = new LightSections();

    @AfterEach
    void free() {
        light.delete();
        embeddings.delete();
        instancers.delete();
    }

    private float matrix(Embedding embedding, int index) {
        long at = embeddings.matrices() + (long) embedding.matrixIndex * Embeddings.MATRIX_BYTES;
        return MemoryUtil.memGetFloat(at + index * 4L);
    }

    @Test
    void aNestedEmbeddingMovesWithItsParent() {
        Embedding ship = embeddings.create(Vec3i.ZERO, null, VisualOwner.NONE);
        Embedding turret = (Embedding) ship.createEmbedding(Vec3i.ZERO);
        // a quarter turn about y, then 10 along x: the turret's own offset must turn with the ship
        Matrix4f turn = new Matrix4f().translation(10, 0, 0).rotateY((float) Math.PI / 2);
        ship.transforms(turn, new Matrix3f().rotateY((float) Math.PI / 2));
        turret.transforms(new Matrix4f().translation(0, 5, 3), new Matrix3f().scaling(2));
        embeddings.flush(false, light);

        assertEquals(10, matrix(ship, 12), 1e-5F, "the pose's translation column");
        assertEquals(13, matrix(turret, 12), 1e-5F, "3 along the ship's z is 3 along the level's x");
        assertEquals(5, matrix(turret, 13), 1e-5F);
        assertEquals(0, matrix(turret, 14), 1e-5F);
        assertEquals(-2, matrix(turret, 18), 1e-5F, "the normal matrix composes the same way");
        assertEquals(0, matrix(turret, 19), "each of its columns is padded to four floats");
        assertEquals(2, matrix(turret, 21), 1e-5F);
        assertEquals(2, matrix(turret, 24), 1e-5F);
    }

    /** A point of the level where the shaders look its light up, by the rows written for {@code embedding}. */
    private Vector3f lit(Embedding embedding, float x, float y, float z) {
        Vector4f point = new Vector4f(x, y, z, 1);
        Vector3f lit = new Vector3f();
        for (int row = 0; row < 3; row++) {
            int at = 28 + row * 4;
            lit.setComponent(row, point.dot(matrix(embedding, at), matrix(embedding, at + 1),
                    matrix(embedding, at + 2), matrix(embedding, at + 3)));
        }
        return lit;
    }

    private int lightStart(Embedding embedding) {
        return Float.floatToRawIntBits(matrix(embedding, 40));
    }

    private static void assertAt(float x, float y, float z, Vector3f actual) {
        assertEquals(0, new Vector3f(x, y, z).distance(actual), 1e-3F, actual.toString());
    }

    @Test
    void aStructureOnAShipIsLitInTheShipsSpaceAndOneInsideItToo() {
        int plot = 1_280_000;
        LongSet wanted = new LongOpenHashSet(new long[] {SectionPos.asLong(0, 4, 0),
                SectionPos.asLong(plot, 4, plot)});
        light.request(wanted);
        light.prepare(Fixtures.withShip(Fixtures.DARK, 7, plot));
        Embedding wagon = embeddings.create(Vec3i.ZERO, null, VisualOwner.NONE);
        wagon.transforms(new Matrix4f().translation(3, 4, 5), new Matrix3f());
        Embedding ship = embeddings.create(Vec3i.ZERO, null, VisualOwner.NONE);
        // the ship's block 2, 70, 1 is the structure's origin; the ship is turned and 10 along x
        ship.transforms(new Matrix4f().translation(10, 0, 0).rotateY((float) Math.PI / 2), new Matrix3f());
        ship.light(new Embedding.Light(7, new Matrix4f().translation(2, 70, 1), 0.5F));
        Embedding turret = (Embedding) ship.createEmbedding(Vec3i.ZERO);
        turret.transforms(new Matrix4f().translation(0, 5, 3), new Matrix3f());
        embeddings.flush(false, light);

        assertAt(-7, 8, 9, lit(wagon, -7, 8, 9));
        assertEquals(0, lightStart(wagon), "the level's table");
        assertEquals(1, matrix(wagon, 41));
        assertAt(2, 70, 1, lit(ship, 10, 0, 0));
        assertAt(2, 70, 4, lit(ship, 13, 0, 0));
        assertEquals(light.start(7), lightStart(ship));
        assertTrue(lightStart(ship) > 0);
        assertEquals(0.5F, matrix(ship, 41));
        assertAt(2, 75, 4, lit(turret, 13, 5, 0));
        assertEquals(light.start(7), lightStart(turret));
        assertEquals(0.5F, matrix(turret, 41));
    }

    @Test
    void aDeletedEmbeddingsSlotIsReused() {
        Embedding first = embeddings.create(Vec3i.ZERO, null, VisualOwner.NONE);
        Embedding second = embeddings.create(Vec3i.ZERO, null, VisualOwner.NONE);
        assertEquals(1, first.matrixIndex, "slot 0 means no embedding");
        assertEquals(2, second.matrixIndex);
        embeddings.flush(false, light);
        assertEquals(3L * Embeddings.MATRIX_BYTES, embeddings.matrixBytes());
        embeddings.create(Vec3i.ZERO, null, VisualOwner.NONE).delete();
        assertEquals(3L * Embeddings.MATRIX_BYTES, embeddings.matrixBytes(), "no matrix until the next flush");

        first.delete();
        embeddings.flush(false, light);
        assertEquals(3, embeddings.create(Vec3i.ZERO, null, VisualOwner.NONE).matrixIndex,
                "the one deleted before it had a matrix");
        assertEquals(1, embeddings.create(Vec3i.ZERO, null, VisualOwner.NONE).matrixIndex);
        assertEquals(4, embeddings.create(Vec3i.ZERO, null, VisualOwner.NONE).matrixIndex);
    }

    @Test
    void anEmbeddingsInstancersDrawInIt() {
        Embedding ship = embeddings.create(new Vec3i(1, 2, 3), null, VisualOwner.NONE);
        assertEquals(new Vec3i(1, 2, 3), ship.renderOrigin());
        DotType type = new DotType(4);
        var model = Fixtures.model(Fixtures.mesh(0, 4));
        var inside = ship.instancerProvider().instancer(type, model, 0);
        PackedInstancer<Dot> outside = instancers.instancer(Fixtures.key(type, model, 0));
        assertSame(ship, ((PackedInstancer<Dot>) inside).key.embedding());
        assertTrue(inside != outside, "the same model in the level is another instancer");
    }
}
