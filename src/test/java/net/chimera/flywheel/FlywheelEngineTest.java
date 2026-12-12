// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.engine_room.flywheel.api.backend.Engine;
import dev.engine_room.flywheel.api.instance.Instancer;
import dev.engine_room.flywheel.api.visual.EntityVisual;
import dev.engine_room.flywheel.api.visualization.EntityVisualizer;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import java.util.ArrayList;
import java.util.List;
import net.chimera.flywheel.Fixtures.Dot;
import net.chimera.flywheel.Fixtures.DotType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

/** The engine hands each frame's draws to its drawer and steps aside when a draw fails. */
final class FlywheelEngineTest {
    private final List<FlywheelEngine.Frame> drawn = new ArrayList<>();
    private final List<RuntimeException> failures = new ArrayList<>();
    private RuntimeException fault;
    private LinkageError missing;
    private boolean deleted;
    private final FlywheelEngine engine = new FlywheelEngine(new FlywheelEngine.Drawer() {
        @Override
        public void draw(FlywheelEngine.Frame frame) {
            if (fault != null) throw fault;
            if (missing != null) throw missing;
            drawn.add(frame);
        }

        @Override
        public void drawCrumbling(FlywheelEngine.Frame frame, List<Engine.CrumblingBlock> blocks) {
            drawn.add(frame);
        }

        @Override
        public void delete() {
            deleted = true;
        }
    }, Fixtures.DARK, failures::add);

    @Test
    void aFrameCarriesTheLevelsDraws() {
        VisualizationContext context = engine.createVisualizationContext();
        Instancer<Dot> dots = context.instancerProvider().instancer(new DotType(4),
                Fixtures.model(Fixtures.mesh(0, 4)), 0);
        dots.createInstance();
        engine.render(null);
        assertEquals(1, drawn.size());
        assertEquals(1, drawn.get(0).draws().size());
        assertSame(dots, drawn.get(0).draws().get(0).instancer);
        engine.delete();
        assertTrue(deleted);
    }

    @Test
    void theBreakingOverlayReadsTheLastFramesDraws() {
        VisualizationContext context = engine.createVisualizationContext();
        Instancer<Dot> dots = context.instancerProvider().instancer(new DotType(4),
                Fixtures.model(Fixtures.mesh(0, 4)), 0);
        dots.createInstance();
        engine.renderCrumbling(null, List.of());
        assertTrue(drawn.get(0).draws().isEmpty(), "nothing is prepared outside a render");
        engine.render(null);
        engine.renderCrumbling(null, List.of());
        assertEquals(1, drawn.get(2).draws().size());
        engine.delete();
    }

    @Test
    void theOriginFollowsTheCameraInSteps() {
        VisualizationContext context = engine.createVisualizationContext();
        Instancer<Dot> dots = context.instancerProvider().instancer(new DotType(4),
                Fixtures.model(Fixtures.mesh(0, 4)), 0);
        Dot dot = dots.createInstance();
        assertFalse(engine.moveOrigin(new Vec3(200, 64, 0)), "within a step of the origin");
        assertEquals(BlockPos.ZERO, engine.renderOrigin());
        assertTrue(dot.handle().isVisible());

        assertTrue(engine.moveOrigin(new Vec3(300.5, 64, -20.5)));
        assertEquals(new BlockPos(300, 64, -21), engine.renderOrigin());
        assertEquals(new BlockPos(300, 64, -21), context.renderOrigin());
        assertFalse(dot.handle().isVisible(), "instances placed against the old origin are dropped");
        engine.delete();
    }

    @Test
    void anEntitysVisualsAndEveryStructureDrawAsAnEntitys() {
        List<VisualizationContext> given = new ArrayList<>();
        VisualOwner owner = VisualOwner.entity("create:contraption");
        EntityVisualizer<Entity> visualizer = new EntityVisualizers.Owned<>(new EntityVisualizer<>() {
            @Override
            public EntityVisual<? super Entity> createVisual(VisualizationContext context, Entity entity,
                                                             float partialTick) {
                given.add(context);
                return null;
            }

            @Override
            public boolean skipVanillaRender(Entity entity) {
                return true;
            }
        }, owner);
        VisualizationContext level = engine.createVisualizationContext();
        visualizer.createVisual(level, null, 0);
        assertFalse(key(level).entity(), "effects draw through the level's context");
        assertTrue(key(given.get(0)).entity());
        assertTrue(key(level.createEmbedding(Vec3i.ZERO)).entity(), "a moving structure is an entity's");
        VisualizationContext nested = given.get(0).createEmbedding(Vec3i.ZERO).createEmbedding(Vec3i.ZERO);
        assertEquals(owner, key(nested).visual(), "nested structures keep the contraption's id");
        assertTrue(visualizer.skipVanillaRender(null));

        VisualizationContext elsewhere = new FlywheelEngine(null, Fixtures.DARK, failures::add)
                .createVisualizationContext();
        visualizer.createVisual(elsewhere, null, 0);
        assertNotSame(given.get(0), given.get(1), "each engine gives its own entity context");
        VisualizationContext foreign = level.createEmbedding(Vec3i.ZERO);
        visualizer.createVisual(foreign, null, 0);
        assertSame(foreign, given.get(2), "any other context passes unchanged");
        engine.delete();
    }

    private static InstancerKey<Dot> key(VisualizationContext context) {
        Instancer<Dot> dots = context.instancerProvider().instancer(new DotType(4),
                Fixtures.model(Fixtures.mesh(0, 4)), 0);
        return ((PackedInstancer<Dot>) dots).key;
    }

    @Test
    void onlyVisualsWithTheSameIdentityShareAnInstancer() {
        var level = engine.createVisualizationContext();
        var type = new DotType(4);
        var model = Fixtures.model(Fixtures.mesh(0, 4));
        var block = level.forVisual(VisualOwner.blockEntity(7));
        assertFalse(key(block).entity());
        var first = block.instancerProvider().instancer(type, model, 0);
        var same = level.forVisual(VisualOwner.blockEntity(7));
        var other = level.forVisual(VisualOwner.blockEntity(8));
        var entity = level.forVisual(VisualOwner.entity("create:package"));
        assertSame(first, same.instancerProvider().instancer(type, model, 0));
        assertNotSame(first, other.instancerProvider().instancer(type, model, 0));
        assertNotSame(first, entity.instancerProvider().instancer(type, model, 0));
        assertNotSame(first, level.instancerProvider().instancer(type, model, 0));
        engine.delete();
    }

    @Test
    void aFlywheelWithoutAMethodWeCallStopsDrawingRatherThanTheGame() {
        missing = new NoSuchMethodError("Material.ambientOcclusion()");
        engine.render(null);
        engine.render(null);
        assertEquals(1, failures.size());
        assertSame(missing, failures.get(0).getCause());
        engine.delete();
    }

    @Test
    void aFailedDrawIsReportedOnceAndDrawingStops() {
        fault = new IllegalStateException("no pipeline");
        engine.render(null);
        engine.render(null);
        engine.renderCrumbling(null, List.of());
        assertEquals(List.of(fault), failures);
        fault = null;
        engine.render(null);
        assertTrue(drawn.isEmpty(), "a failed engine draws nothing more");
        engine.delete();
    }
}
