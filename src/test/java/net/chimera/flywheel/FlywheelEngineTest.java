// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.engine_room.flywheel.api.backend.Engine;
import dev.engine_room.flywheel.api.backend.RenderContext;
import dev.engine_room.flywheel.api.instance.Instancer;
import dev.engine_room.flywheel.api.material.Material;
import dev.engine_room.flywheel.api.model.Mesh;
import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.api.visual.EntityVisual;
import dev.engine_room.flywheel.api.visualization.EntityVisualizer;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import dev.engine_room.flywheel.lib.material.SimpleMaterial;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.List;
import net.chimera.flywheel.Fixtures.Dot;
import net.chimera.flywheel.Fixtures.DotType;
import net.chimera.flywheel.vanilla.GameModelMaterial;
import net.chimera.render.shader.InstancedPasses;
import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderBuffers;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.Vec3i;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

/** The engine hands each frame's draws to its drawer and steps aside when a draw fails. */
final class FlywheelEngineTest {
    private static final InstancedPasses.Casters CONTRAPTIONS =
            new InstancedPasses.Casters(true, false, false, false);

    private final List<FlywheelEngine.Frame> drawn = new ArrayList<>();
    private final List<FlywheelEngine.Frame> uploads = new ArrayList<>();
    private final List<FlywheelEngine.Frame> shadows = new ArrayList<>();
    private final List<RuntimeException> failures = new ArrayList<>();
    private RuntimeException fault;
    private LinkageError missing;
    private boolean deleted;
    private int rebuilds;
    private final Fixtures.Ids ids = new Fixtures.Ids();
    private final FlywheelEngine.Drawer drawer = new FlywheelEngine.Drawer() {
        @Override
        public void prepare(FlywheelEngine.Frame frame) {
            uploads.add(frame);
        }

        @Override
        public void drawShadowCasters(FlywheelEngine.Frame frame, InstancedPasses.Casters casters) {
            assertTrue(casters.entities());
            assertFalse(casters.blockEntities());
            shadows.add(frame);
        }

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
    };
    private final FlywheelEngine engine = engine(Fixtures.DARK);

    private FlywheelEngine engine(LightSections.Source light) {
        return new FlywheelEngine(drawer, new Instancers(ids, () -> ids.entities), light, () -> rebuilds++,
                failures::add);
    }

    private record View(LevelRenderer renderer, ClientLevel level, RenderBuffers buffers, Matrix4fc modelView,
                        Matrix4fc projection, Matrix4fc viewProjection, Camera camera, float partialTick)
            implements RenderContext {
        View() {
            this(null, null, null, null, null, null, null, 0);
        }
    }

    @Test
    void shadowsAndTheLevelShareTheCurrentContraptionPoseAndUpload() {
        VisualOwner owner = engine.instancers.owners.entity("create:contraption");
        Embedding train = engine.embeddings.create(Vec3i.ZERO, null, owner);
        Dot dot = train.instancerProvider().instancer(new DotType(4), Fixtures.model(Fixtures.mesh(0, 4)), 0)
                .createInstance();
        for (int x = 1; x <= 2; x++) {
            View view = new View();
            int position = x;
            InstancedPasses.offerShadowDraw(() -> {
                // the dispatcher finishes the visual's work before calling the engine
                train.transforms(new Matrix4f().translation(position, 0, 0), new Matrix3f());
                dot.value = position;
                dot.setChanged();
                engine.render(view);
            });
            InstancedPasses.drawShadowCasters(CONTRAPTIONS);
            assertEquals(x, shadows.size());
            assertEquals(x - 1, drawn.size());
            FlywheelEngine.Frame shadow = shadows.get(x - 1);
            assertEquals(owner, shadow.draws().getFirst().instancer.key.visual());
            long pose = shadow.embeddings().matrices() + (long) train.matrixIndex * Embeddings.MATRIX_BYTES;
            assertEquals(x, MemoryUtil.memGetFloat(pose + 12 * Float.BYTES));
            assertEquals(x, MemoryUtil.memGetInt(shadow.draws().getFirst().instancer.data()));

            engine.render(view);
            assertEquals(x, engine.instancers.frame());
            assertEquals(x, uploads.size());
            assertSame(shadow, uploads.get(x - 1));
            assertSame(shadow, drawn.get(x - 1));
        }
        engine.delete();
    }

    @Test
    void skippedCastersLeavePreparationToTheLevelAndNeverReplayAnOldDispatch() {
        View view = new View();
        InstancedPasses.offerShadowDraw(() -> engine.render(view));
        InstancedPasses.drawShadowCasters(new InstancedPasses.Casters(false, false, false, false));
        InstancedPasses.drawShadowCasters(CONTRAPTIONS);
        assertTrue(uploads.isEmpty());
        engine.render(view);
        assertEquals(1, uploads.size());
        assertSame(uploads.getFirst(), drawn.getFirst());
        engine.delete();
    }

    @Test
    void aSkippedLevelDrawCannotLendTheNextFrameItsSlot() {
        View first = new View();
        InstancedPasses.offerShadowDraw(() -> engine.render(first));
        InstancedPasses.drawShadowCasters(CONTRAPTIONS);
        InstancedPasses.drawShadowCasters(CONTRAPTIONS);
        engine.render(new View());
        assertEquals(1, shadows.size());
        assertEquals(2, uploads.size());
        assertSame(uploads.getLast(), drawn.getFirst());
        engine.delete();
    }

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

    /** Sable forgets its ships' embeddings when Flywheel makes the visuals again. */
    @Test
    void anotherOriginFreesEveryEmbedding() {
        for (int i = 1; i < 4; i++) {
            Embedding ship = engine.embeddings.create(Vec3i.ZERO, null, VisualOwner.NONE);
            assertEquals(1, ship.matrixIndex, "round " + i);
            assertTrue(engine.moveOrigin(new Vec3(i * 300, 0, 0)));
            engine.render(new View());
        }
        engine.delete();
    }

    @Test
    void aShipsLightIsLaidOutBeforeItsStructuresAreWritten() {
        int plot = 1_280_000;
        FlywheelEngine ships = engine(Fixtures.withShip(Fixtures.DARK, 2, plot));
        Embedding ship = ships.embeddings.create(Vec3i.ZERO, null, VisualOwner.NONE);
        ship.light(new Embedding.Light(2, new Matrix4f(), 1));
        ships.lightSections(new LongOpenHashSet(new long[] {SectionPos.asLong(plot, 4, plot)}));
        ships.render(new View());
        long written = ships.embeddings.matrices() + (long) ship.matrixIndex * Embeddings.MATRIX_BYTES;
        assertTrue(ships.light.start(2) > 0);
        assertEquals(ships.light.start(2), MemoryUtil.memGetInt(written + 40 * Float.BYTES));
        ships.delete();
    }

    @Test
    void anEntitysVisualsAndEveryStructureDrawAsAnEntitys() {
        List<VisualizationContext> given = new ArrayList<>();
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
        }, "create:contraption");
        VisualizationContext level = engine.createVisualizationContext();
        visualizer.createVisual(level, null, 0);
        assertFalse(key(level).entity(), "effects draw through the level's context");
        assertTrue(key(given.get(0)).entity());
        assertTrue(key(level.createEmbedding(Vec3i.ZERO)).entity(), "a moving structure is an entity's");
        VisualizationContext nested = given.get(0).createEmbedding(Vec3i.ZERO).createEmbedding(Vec3i.ZERO);
        assertEquals(engine.instancers.owners.entity("create:contraption"), key(nested).visual(),
                "nested structures keep the contraption's id");
        assertTrue(visualizer.skipVanillaRender(null));

        VisualizationContext elsewhere = new FlywheelEngine(null, new Instancers(), Fixtures.DARK, () -> {},
                failures::add).createVisualizationContext();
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
    void visualsThePackGivesTheSameIdShareAnInstancer() {
        var level = engine.createVisualizationContext();
        var type = new DotType(4);
        var model = Fixtures.model(Fixtures.mesh(0, 4));
        var mapped = level.forBlockEntity(7);
        assertFalse(key(mapped).entity());
        var first = mapped.instancerProvider().instancer(type, model, 0);
        assertSame(first, level.forBlockEntity(7).instancerProvider().instancer(type, model, 0));
        var unmapped = level.forBlockEntity(8).instancerProvider().instancer(type, model, 0);
        assertNotSame(first, unmapped);
        assertSame(unmapped, level.forBlockEntity(9).instancerProvider().instancer(type, model, 0),
                "blocks the pack leaves unnamed share one");
        var entity = level.forEntity("create:package").instancerProvider().instancer(type, model, 0);
        assertNotSame(first, entity);
        assertNotSame(unmapped, entity);
        assertNotSame(first, level.instancerProvider().instancer(type, model, 0));
        engine.delete();
    }

    /** Sable makes a ship's space from the level's context, so the space itself has no owner. */
    @Test
    void aBlockEntityOnAShipHasItsOwnIdAndOneOnAContraptionTheContraptions() {
        var level = engine.createVisualizationContext();
        Embedding ship = (Embedding) level.createEmbedding(Vec3i.ZERO);
        VisualizationContext chest = ship.forBlockEntity(7);
        assertEquals(new VisualOwner(false, 42), key(chest).visual());
        assertSame(ship, key(chest).embedding());
        assertEquals(key(chest).visual(), key(chest.createEmbedding(Vec3i.ZERO)).visual());

        Embedding train = (Embedding) level.forEntity("create:contraption").createEmbedding(Vec3i.ZERO);
        assertSame(train, train.forBlockEntity(7));
        engine.delete();
    }

    /** A structure's own parts cast as entities. */
    @Test
    void aChestOnAShipCastsAsABlockEntityAndOneOnAContraptionAsAnEntity() {
        var level = engine.createVisualizationContext();
        Material chest = new GameModelMaterial(SimpleMaterial.builder());
        assertFalse(draw(((Embedding) level.createEmbedding(Vec3i.ZERO)).forBlockEntity(7), chest).entity());
        VisualizationContext train = level.forEntity("create:contraption").createEmbedding(Vec3i.ZERO);
        assertTrue(draw(train, chest).entity());
        assertTrue(draw(level.createEmbedding(Vec3i.ZERO), SimpleMaterial.builder().build()).entity());
        engine.delete();
    }

    private InstancedDraw draw(VisualizationContext context, Material material) {
        Mesh mesh = Fixtures.mesh(0, 4);
        Instancer<Dot> dots = context.instancerProvider().instancer(new DotType(4),
                Fixtures.model(new Model.ConfiguredMesh(material, mesh)), 0);
        dots.createInstance();
        return engine.instancers.prepare(false).stream()
                .filter(draw -> draw.instancer == dots).findFirst().orElseThrow();
    }

    @Test
    void newIdsForAMadeVisualHaveFlywheelMakeItAgain() {
        engine.createVisualizationContext().forBlockEntity(7);
        engine.render(null);
        ids.blockId = 60000;
        ids.version = new Object();
        engine.render(null);
        assertEquals(1, rebuilds);
        engine.render(null);
        assertEquals(1, rebuilds, "once for each change");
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
