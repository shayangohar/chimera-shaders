// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.engine_room.flywheel.api.material.Transparency;
import dev.engine_room.flywheel.api.model.Mesh;
import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.lib.material.SimpleMaterial;
import java.util.List;
import net.chimera.flywheel.Fixtures.Dot;
import net.chimera.flywheel.Fixtures.DotType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Instancers turn into draws once they hold instances and give everything back once they don't. */
final class InstancersTest {
    private final Instancers instancers = new Instancers();
    private final DotType type = new DotType(4);

    @AfterEach
    void free() {
        instancers.delete();
    }

    @Test
    void anInstancerDrawsOnceItHoldsAnInstance() {
        Model model = Fixtures.model(Fixtures.mesh(0, 4));
        PackedInstancer<Dot> empty = instancers.instancer(Fixtures.key(type, model, 0));
        assertSame(empty, instancers.instancer(Fixtures.key(type, model, 0)));
        assertTrue(instancers.prepare().isEmpty());
        PackedInstancer<Dot> next = instancers.instancer(Fixtures.key(type, model, 0));
        assertNotSame(empty, next, "an instancer no frame needed is forgotten");

        next.createInstance();
        List<InstancedDraw> draws = instancers.prepare();
        assertEquals(1, draws.size());
        assertSame(next, draws.get(0).instancer);
        assertTrue(draws.get(0).mesh.drawable());
        assertSame(draws, instancers.prepare(), "the list is kept between frames");
        assertEquals(1, draws.size());
    }

    @Test
    void drawsGoByBiasThenMeshThenMaterial() {
        Mesh mesh = Fixtures.mesh(0, 4);
        SimpleMaterial opaque = SimpleMaterial.builder().build();
        SimpleMaterial translucent = SimpleMaterial.builder().transparency(Transparency.TRANSLUCENT).build();
        Model two = Fixtures.model(new Model.ConfiguredMesh(translucent, mesh), new Model.ConfiguredMesh(opaque, mesh));
        Model see = Fixtures.model(new Model.ConfiguredMesh(translucent, mesh));
        Model solid = Fixtures.model(new Model.ConfiguredMesh(opaque, mesh));
        PackedInstancer<Dot> late = instancers.instancer(Fixtures.key(type, two, 5));
        PackedInstancer<Dot> glass = instancers.instancer(Fixtures.key(type, see, 0));
        PackedInstancer<Dot> stone = instancers.instancer(Fixtures.key(type, solid, 0));
        late.createInstance();
        glass.createInstance();
        stone.createInstance();

        List<InstancedDraw> draws = instancers.prepare();
        assertEquals(4, draws.size());
        assertSame(stone, draws.get(0).instancer, "opaque sorts before translucent");
        assertSame(glass, draws.get(1).instancer);
        assertSame(late, draws.get(2).instancer, "a higher bias draws later");
        assertSame(translucent, draws.get(2).material, "a model's meshes keep their order");
        assertSame(opaque, draws.get(3).material);
    }

    @Test
    void anEmptiedInstancerGivesItsDrawsAndMeshesBack() {
        PackedInstancer<Dot> dots = instancers.instancer(Fixtures.key(type, Fixtures.model(Fixtures.mesh(0, 4)), 0));
        Dot dot = dots.createInstance();
        assertEquals(1, instancers.prepare().size());
        assertTrue(instancers.meshes.vertexBytes() > 0);

        dot.delete();
        dots.compact();
        assertTrue(instancers.prepare().isEmpty());
        assertEquals(0, instancers.meshes.vertexBytes());
    }

    @Test
    void aModelThatCannotDrawGetsNoDraws() {
        PackedInstancer<Dot> hollow = instancers.instancer(Fixtures.key(type, Fixtures.model(), 0));
        Model broken = Fixtures.model(new Model.ConfiguredMesh(null, Fixtures.mesh(0, 4)));
        PackedInstancer<Dot> unfinished = instancers.instancer(Fixtures.key(type, broken, 0));
        hollow.createInstance();
        unfinished.createInstance();
        assertTrue(instancers.prepare().isEmpty());
    }

    @Test
    void clearingEmptiesEveryInstancer() {
        PackedInstancer<Dot> dots = instancers.instancer(Fixtures.key(type, Fixtures.model(Fixtures.mesh(0, 4)), 0));
        dots.createInstance();
        instancers.prepare();
        instancers.clear();
        assertEquals(0, dots.instanceCount());
        assertTrue(instancers.prepare().isEmpty());
    }
}
