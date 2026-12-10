// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.engine_room.flywheel.api.backend.Engine;
import dev.engine_room.flywheel.api.instance.Instancer;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import java.util.ArrayList;
import java.util.List;
import net.chimera.flywheel.Fixtures.Dot;
import net.chimera.flywheel.Fixtures.DotType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

/** The engine hands each frame's draws to its drawer and steps aside when a draw fails. */
final class FlywheelEngineTest {
    private final List<FlywheelEngine.Frame> drawn = new ArrayList<>();
    private final List<RuntimeException> failures = new ArrayList<>();
    private RuntimeException fault;
    private boolean deleted;
    private final FlywheelEngine engine = new FlywheelEngine(new FlywheelEngine.Drawer() {
        @Override
        public void draw(FlywheelEngine.Frame frame) {
            if (fault != null) throw fault;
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
        context.createEmbedding(new Vec3i(4, 5, 6));
        engine.render(null);
        assertEquals(1, drawn.size());
        assertEquals(1, drawn.get(0).draws().size());
        assertSame(dots, drawn.get(0).draws().get(0).instancer);
        assertTrue(drawn.get(0).embeddings().any());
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
