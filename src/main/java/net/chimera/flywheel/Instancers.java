// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's DrawManager and InstancedDrawManager, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.backend.RenderContext;
import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.api.task.Plan;
import dev.engine_room.flywheel.lib.task.ForEachPlan;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Supplier;
import net.chimera.render.shader.ChimeraEntityBridge;
import net.chimera.shaderpack.PackEntityIdResolver;

/** Every instancer of an engine, and the draws they add up to. */
final class Instancers {
    final MeshPool meshes;
    final BlockIds blocks;
    final Supplier<PackEntityIdResolver> entities;
    private final Map<InstancerKey<?>, PackedInstancer<?>> instancers = new ConcurrentHashMap<>();
    /** Instancers no frame has seen yet. */
    private final Queue<PackedInstancer<?>> created = new ConcurrentLinkedQueue<>();
    private final List<InstancedDraw> draws = new ArrayList<>();
    /** The instancers that draw, in the order they began to; their packed data sits in one buffer in this order. */
    private final List<PackedInstancer<?>> drawn = new ArrayList<>();
    private boolean sorted = true;
    private long frame;
    private long laidOutAt;
    private int instanceWords;
    private boolean motion;

    Instancers() {
        this(BlockIds.PACK, ChimeraEntityBridge::entityIds);
    }

    Instancers(BlockIds blocks, Supplier<PackEntityIdResolver> entities) {
        this.blocks = blocks;
        this.entities = entities;
        meshes = new MeshPool(blocks);
    }

    /** The instancer for a key, made on first request; any thread may ask. */
    @SuppressWarnings("unchecked")
    <I extends Instance> PackedInstancer<I> instancer(InstancerKey<I> key) {
        return (PackedInstancer<I>) instancers.computeIfAbsent(key, this::create);
    }

    private PackedInstancer<?> create(InstancerKey<?> key) {
        PackedInstancer<?> instancer = new PackedInstancer<>(key, this);
        // a model that could never draw gets no draws, so no resources
        if (drawable(key.model())) created.add(instancer);
        return instancer;
    }

    private static boolean drawable(Model model) {
        if (model.meshes().isEmpty()) return false;
        for (Model.ConfiguredMesh mesh : model.meshes()) {
            if (mesh.mesh() == null || !MaterialBits.complete(mesh.material())) return false;
        }
        return true;
    }

    /** Closes every instancer's gaps, one task each. */
    Plan<RenderContext> framePlan() {
        return ForEachPlan.<PackedInstancer<?>, RenderContext>of(() -> new ArrayList<>(instancers.values()),
                PackedInstancer::compact);
    }

    /**
     * Brings the instancers and the draw list up to date for a frame, keeping last frame's poses when
     * {@code motion}; render thread, after the frame plan.
     */
    List<InstancedDraw> prepare(boolean motion) {
        this.motion = motion;
        frame++;
        for (PackedInstancer<?> instancer = created.poll(); instancer != null; instancer = created.poll()) {
            if (instancer.instanceCount() > 0) addDraws(instancer);
        }
        instancers.values().removeIf(instancer -> {
            if (instancer.instanceCount() > 0) {
                // an instancer whose model can't draw holds instances nothing reads
                if (!instancer.draws.isEmpty()) instancer.pack(frame);
                return false;
            }
            instancer.delete();
            return true;
        });
        draws.removeIf(InstancedDraw::deleted);
        drawn.removeIf(instancer -> instancer.draws.isEmpty());
        layOut();
        if (!sorted) {
            draws.sort(InstancedDraw.ORDER);
            sorted = true;
        }
        meshes.flush();
        return draws;
    }

    /**
     * Gives each drawing instancer its span of the shared buffer, then room for any saved poses after them all; a
     * span that moves dates the whole layout.
     */
    private void layOut() {
        int base = 0;
        for (PackedInstancer<?> instancer : drawn) {
            if (instancer.base != base) {
                instancer.base = base;
                laidOutAt = frame;
            }
            base += instancer.capacityWords();
        }
        for (PackedInstancer<?> instancer : drawn) base = instancer.layOutPrevious(base);
        instanceWords = base;
    }

    /** Whether this frame keeps last frame's poses for object motion. */
    boolean motion() {
        return motion;
    }

    /** The draws as the last {@link #prepare} left them. */
    List<InstancedDraw> draws() {
        return draws;
    }

    /** The instancers the draws belong to. */
    List<PackedInstancer<?>> drawn() {
        return drawn;
    }

    /** Counts the frames prepared. */
    long frame() {
        return frame;
    }

    /** The last frame in which an instancer's span of the shared buffer moved. */
    long laidOutAt() {
        return laidOutAt;
    }

    /** The shared instance buffer's size in uints. */
    int instanceWords() {
        return instanceWords;
    }

    private void addDraws(PackedInstancer<?> instancer) {
        List<Model.ConfiguredMesh> meshList = instancer.key.model().meshes();
        for (int i = 0; i < meshList.size(); i++) {
            Model.ConfiguredMesh configured = meshList.get(i);
            InstancedDraw draw = new InstancedDraw(instancer, meshes.acquire(configured.mesh()),
                    configured.material(), i);
            instancer.draws.add(draw);
            draws.add(draw);
        }
        drawn.add(instancer);
        sorted = false;
    }

    /** Empties every instancer; the render origin moved and Flywheel rebuilds its visuals. */
    void clear() {
        instancers.values().forEach(PackedInstancer::clear);
    }

    void delete() {
        instancers.values().forEach(PackedInstancer::delete);
        instancers.clear();
        created.clear();
        draws.clear();
        drawn.clear();
        meshes.delete();
    }
}
