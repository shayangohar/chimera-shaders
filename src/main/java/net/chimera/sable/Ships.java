// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable;

import dev.ryanhcode.sable.api.sublevel.ClientSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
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
 * over again if Chimera's fails. Render thread only, but for {@link #finished}.
 */
public final class Ships {
    static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    static final ShipBuilds BUILDS = new ShipBuilds();
    /** Every ship Chimera holds meshes for. */
    static final Set<ShipRenderData> LIVE = new LinkedHashSet<>();
    /** How long the meshes get before Chimera takes over with what there is. */
    private static final long PATIENCE_NANOS = 10_000_000_000L;
    private static final ShipDrawer DRAWER = new ShipDrawer();
    private static ShipDispatcher dispatcher;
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
        ShipPasses.set(DRAWER);
    }

    /** Chimera's dispatcher while it draws the ships, else null for Sable's. */
    public static SubLevelRenderDispatcher dispatcher() {
        return dispatcher;
    }

    static boolean drawing() {
        return dispatcher != null;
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

    /** Whether {@code result} is a ship's, on any thread. */
    public static boolean holds(CompileResult result) {
        return result.renderSection instanceof ShipSection;
    }

    /** Takes a ship's finished build, on any thread. */
    public static void finished(CompileResult result) {
        BUILDS.finished(result);
    }

    /** Sorts from a camera, given from a section's origin. */
    @FunctionalInterface
    public interface Sorter {
        void sort(float x, float y, float z);
    }

    /** Has {@code sorter} sort from the camera as {@code section}'s ship sees it; false for one of the world's. */
    public static boolean sort(RenderSection section, Sorter sorter) {
        if (!(section instanceof ShipSection ship)) return false;
        Vector3fc camera = ship.camera();
        sorter.sort(camera.x(), camera.y(), camera.z());
        return true;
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
                if (drawing()) handOver(level, null);
                dropPrepared();
            }
            BUILDS.upload(false);
            if (ready && !drawing() && DRAWER.pipelinesReady()) prepare(level);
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
        if (settled || System.nanoTime() - preparedSince > PATIENCE_NANOS) handOver(level, new ShipDispatcher());
    }

    /** Gives the ships to {@code next}, or back to Sable when null. */
    private static void handOver(ClientLevel level, ShipDispatcher next) {
        ShipDispatcher last = dispatcher;
        dispatcher = next;
        in(level).forEach(ClientSubLevel::updateRenderData);
        if (last != null) last.free();
        // ships that went while their meshes were made
        dropPrepared();
        // nothing is left in the buffers
        if (next == null) reset();
        LOGGER.debug("[chimera] ships: {} draws {}", next == null ? "Sable" : "Chimera", in(level).size());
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
        dispatcher = null;
        dropPrepared();
        List.copyOf(LIVE).forEach(ShipRenderData::close);
        reset();
    }
}
