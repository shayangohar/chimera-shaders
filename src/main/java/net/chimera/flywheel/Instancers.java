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

/** Every instancer of an engine, and the draws they add up to. */
final class Instancers {
    final MeshPool meshes = new MeshPool();
    private final Map<InstancerKey<?>, PackedInstancer<?>> instancers = new ConcurrentHashMap<>();
    /** Instancers no frame has seen yet. */
    private final Queue<PackedInstancer<?>> created = new ConcurrentLinkedQueue<>();
    private final List<InstancedDraw> draws = new ArrayList<>();
    private boolean sorted = true;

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

    /** Brings the instancers and the draw list up to date for a frame; render thread, after the frame plan. */
    List<InstancedDraw> prepare() {
        for (PackedInstancer<?> instancer = created.poll(); instancer != null; instancer = created.poll()) {
            if (instancer.instanceCount() > 0) addDraws(instancer);
        }
        instancers.values().removeIf(instancer -> {
            if (instancer.instanceCount() > 0) {
                // an instancer whose model can't draw holds instances nothing reads
                if (!instancer.draws.isEmpty()) instancer.pack();
                return false;
            }
            instancer.delete();
            return true;
        });
        draws.removeIf(InstancedDraw::deleted);
        if (!sorted) {
            draws.sort(InstancedDraw.ORDER);
            sorted = true;
        }
        meshes.flush();
        return draws;
    }

    /** The draws as the last {@link #prepare} left them. */
    List<InstancedDraw> draws() {
        return draws;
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
        meshes.delete();
    }
}
