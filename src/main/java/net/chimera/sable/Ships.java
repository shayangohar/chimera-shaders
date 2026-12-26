// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable;

import dev.ryanhcode.sable.api.sublevel.ClientSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.BoundingBox3d;
import dev.ryanhcode.sable.companion.math.BoundingBox3ic;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import dev.ryanhcode.sable.sublevel.render.dispatcher.SubLevelRenderDispatcher;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.chimera.render.ChimeraMainPass;
import net.chimera.render.ChimeraRenderer;
import net.chimera.render.LaneVariants;
import net.chimera.render.ShadowCullingFrustum.Extent;
import net.chimera.render.ShipLane;
import net.chimera.render.ShipPasses;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;
import net.vulkanmod.render.chunk.RenderSection;
import net.vulkanmod.render.chunk.build.task.CompileResult;
import org.joml.Vector3d;
import org.joml.Vector3fc;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Decides who draws Sable's ships: Chimera while a pack is loaded that it can build ship programs from, else Sable's
 * own renderer, which knows no packs. Sable's keeps drawing until Chimera's programs and meshes are ready, and takes
 * over again if Chimera's fails. Render thread only, but for {@link #holds}, {@link #finished} and {@link #camera}.
 */
public final class Ships {
    static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    static final ShipBuilds BUILDS = new ShipBuilds();
    /** Every ship Chimera holds meshes for. */
    static final Set<ShipRenderData> LIVE = new LinkedHashSet<>();
    /** How long the meshes get before Chimera takes over with what there is. */
    private static final long PATIENCE_NANOS = 10_000_000_000L;
    /** How far propellers, ropes and riders may reach past a ship's blocks. */
    private static final double PARTS = 128;
    private static final ShipDrawer DRAWER = new ShipDrawer();
    private static final ShipDispatcher DISPATCHER = new ShipDispatcher();
    private static boolean drawing;
    /** The meshes being made while Sable still draws; null when none are. */
    private static Map<ClientSubLevel, ShipRenderData> prepared;
    private static long preparedSince;
    /** The pack's programs, all it has for ships or none. */
    private static final Map<ShipLane, ShipProgram> PROGRAMS = new EnumMap<>(ShipLane.class);
    /** The pack's programs that failed, not to be tried again. */
    private static LaneVariants failed;
    private static LaneVariants current;
    private static long frame;

    private Ships() {
    }

    /** Once, when Sable is installed. */
    public static void register() {
        ShipPasses.set(DRAWER, new ShipBlockEntities());
    }

    /** Chimera's dispatcher while it draws the ships, else null for Sable's. */
    public static SubLevelRenderDispatcher dispatcher() {
        return drawing ? DISPATCHER : null;
    }

    static boolean drawing() {
        return drawing;
    }

    static long frame() {
        return frame;
    }

    /** Null when the pack has none for {@code lane}, or not yet. */
    static ShipProgram program(ShipLane lane) {
        ChimeraMainPass pass = ChimeraRenderer.getMainPass();
        // a pack change after the frame began has destroyed the last pack's
        return pass != null && pass.shipVariants(ShipLane.TERRAIN) == current ? PROGRAMS.get(lane) : null;
    }

    /** What {@code ship} was given while Sable still drew it, or null. */
    static ShipRenderData takePrepared(ClientSubLevel ship) {
        ShipRenderData data = prepared == null ? null : prepared.remove(ship);
        if (data != null) {
            // Sable told only its own of changes meanwhile; the meshes show until they are built again
            data.resize();
            data.rebuild();
        }
        return data;
    }

    public static boolean holds(CompileResult result) {
        return result.renderSection instanceof ShipSection;
    }

    public static void finished(CompileResult result) {
        BUILDS.finished(result);
    }

    /** The camera from {@code section}'s origin as its ship sees it; null for one of the world's. */
    public static Vector3fc camera(RenderSection section) {
        return section instanceof ShipSection ship ? ship.camera() : null;
    }

    /** At the start of every frame, once VulkanMod has taken up the world's meshes. */
    public static void beginFrame() {
        frame++;
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) return;
        // the last ship may have been a large one
        if (LIVE.isEmpty()) BUILDS.reset(LIVE);
        BUILDS.beginFrame();
        try {
            boolean ready = programs();
            if (!ready) {
                if (drawing) handOver(level, false);
                dropPrepared();
            }
            BUILDS.upload(false);
            if (ready && !drawing && DRAWER.pipelinesReady()) prepare(level);
        } catch (RuntimeException | LinkageError failure) {
            fail(failure);
        }
    }

    /** Whether the pack's ship programs are built; asks for them when they are not. */
    private static boolean programs() {
        PROGRAMS.clear();
        ChimeraMainPass pass = ChimeraRenderer.packProjectionActive() ? ChimeraRenderer.getMainPass() : null;
        current = pass == null ? null : pass.shipVariants(ShipLane.TERRAIN);
        if (current == null || current == failed || pass.shipVariants(ShipLane.WATER) == null) return false;
        boolean built = true;
        for (ShipLane lane : ShipLane.values()) {
            LaneVariants variants = pass.shipVariants(lane);
            // the pack draws no shadows
            if (variants == null) continue;
            ShipProgram program = ShipProgram.get(variants);
            if (program == null) built = false;
            else PROGRAMS.put(lane, program);
        }
        if (!built) PROGRAMS.clear();
        return built;
    }

    /** Has the ships in the level meshed while Sable draws them, then takes over. */
    private static void prepare(ClientLevel level) {
        if (prepared == null) {
            prepared = new HashMap<>();
            preparedSince = System.nanoTime();
        }
        boolean settled = true;
        for (ClientSubLevel ship : in(level)) {
            ShipRenderData data = prepared.computeIfAbsent(ship, ShipRenderData::new);
            build(data, Minecraft.getInstance().gameRenderer.getMainCamera());
            settled &= data.settled();
        }
        if (failed == current) return;
        if (settled || System.nanoTime() - preparedSince > PATIENCE_NANOS) handOver(level, true);
    }

    /** Gives the ships to Chimera, or back to Sable. */
    private static void handOver(ClientLevel level, boolean ours) {
        drawing = ours;
        in(level).forEach(ClientSubLevel::updateRenderData);
        // ships that went while their meshes were made
        dropPrepared();
        // nothing is left in the buffers
        if (!ours) reset();
        LOGGER.debug("[chimera] ships: {} draws {}", ours ? "Chimera" : "Sable", in(level).size());
    }

    private static void dropPrepared() {
        if (prepared == null) return;
        List<ShipRenderData> left = new ArrayList<>(prepared.values());
        prepared = null;
        left.forEach(ShipRenderData::close);
    }

    private static List<ClientSubLevel> in(ClientLevel level) {
        ClientSubLevelContainer container = SubLevelContainer.getContainer(level);
        return container == null ? List.of() : container.getAllSubLevels().stream()
                .filter(ship -> !ship.isRemoved()).toList();
    }

    /**
     * As ShipPasses asks. From each ship's blocks and where it shows this frame, since Sable's own bounds are the last
     * tick's.
     */
    static Extent withShips(Extent ground, double cameraX, double cameraY, double cameraZ) {
        ClientLevel level = Minecraft.getInstance().level;
        Extent reached = ground;
        for (ClientSubLevel ship : level == null ? List.<ClientSubLevel>of() : in(level)) {
            BoundingBox3ic blocks = ship.getPlot().getBoundingBox();
            if (blocks == null || blocks.minX() > blocks.maxX()) return null;
            BoundingBox3d shown = new BoundingBox3d(blocks.minX(), blocks.minY(), blocks.minZ(), blocks.maxX() + 1,
                    blocks.maxY() + 1, blocks.maxZ() + 1).transform(ship.renderPose());
            shown.move(-cameraX, -cameraY, -cameraZ).expand(PARTS);
            reached = reached.with(shown.minX, shown.minY, shown.minZ, shown.maxX, shown.maxY, shown.maxZ);
        }
        return reached;
    }

    /** Leaves the ships to Sable when it fails, since Sable crashes the game with what it throws. */
    static void build(ShipRenderData data, Camera camera) {
        Vec3 position = camera.getPosition();
        try {
            BUILDS.build(data, new Vector3d(position.x, position.y, position.z));
        } catch (RuntimeException | LinkageError failure) {
            fail(failure);
        }
    }

    /** Leaves this pack's ships to Sable; the next frame hands them over. */
    static void fail(Throwable failure) {
        if (failed != null && failed == current) return;
        failed = current;
        PROGRAMS.clear();
        LOGGER.error("[chimera] ships: drawing them under the pack failed, so Sable draws them", failure);
    }

    /** VulkanMod has dropped every mesh, as when the terrain vertex changes. */
    public static void reset() {
        DRAWER.forget();
        BUILDS.reset(LIVE);
    }

    /** The level is about to change, and Sable closes nothing it held in the old one. */
    public static void leaveLevel() {
        drawing = false;
        dropPrepared();
        List.copyOf(LIVE).forEach(ShipRenderData::close);
        reset();
    }
}
