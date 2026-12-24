// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// The overlay's material and its one draw per instance follow Flywheel's CommonCrumbling and
// InstancedDrawManager, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.backend.Engine;
import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.api.material.CardinalLightingMode;
import dev.engine_room.flywheel.api.material.Material;
import dev.engine_room.flywheel.api.material.Transparency;
import dev.engine_room.flywheel.api.material.WriteMask;
import dev.engine_room.flywheel.lib.material.CutoutShaders;
import dev.engine_room.flywheel.lib.material.FogShaders;
import dev.engine_room.flywheel.lib.material.LightShaders;
import dev.engine_room.flywheel.lib.material.SimpleMaterial;
import java.util.ArrayList;
import java.util.List;

/** The block-breaking overlay over instances: each broken instance's meshes again, in the overlay's material. */
final class Crumbling {
    private Crumbling() {
    }

    /**
     * The overlay's draws for {@code blocks}, their values in {@code slot} after the listed draws', as many as fit;
     * the slot makes room for the rest from its next copy.
     */
    static List<DrawCall> calls(FlywheelEngine.Frame frame, List<Engine.CrumblingBlock> blocks, SlotData<?> slot) {
        List<DrawCall> calls = new ArrayList<>();
        int wanted = 0;
        for (Engine.CrumblingBlock block : blocks) {
            for (Instance instance : block.instances()) {
                // an instance hidden or added since the last frame has no place in the frame's copy
                if (!(instance.handle() instanceof Handle<?> handle)
                        || !(handle.state instanceof PackedInstancer<?> instancer)
                        || handle.index < 0 || handle.index >= instancer.packedCount()) {
                    continue;
                }
                for (InstancedDraw draw : frame.draws()) {
                    if (draw.instancer != instancer || !draw.mesh.drawable()) continue;
                    wanted++;
                    if (calls.size() == slot.extraDraws()) continue;
                    Material material = material(draw.material);
                    int at = frame.draws().size() + calls.size();
                    slot.writeDraw(at, draw, material, false);
                    calls.add(new DrawCall(at, draw,
                            ProgramKey.of(instancer.key.type(), material,
                                    ProgramKey.Context.of(instancer.key.embedding() != null, true)),
                            material, handle.index, 1, block.progress()));
                }
            }
        }
        slot.wantExtraDraws(wanted);
        return calls;
    }

    /** {@code base} as the overlay draws it: blended once over what is there, a little in front, colour only. */
    private static Material material(Material base) {
        return SimpleMaterial.builderOf(base).fog(FogShaders.NONE).cutout(CutoutShaders.ONE_TENTH)
                .light(LightShaders.SMOOTH_WHEN_EMBEDDED).backfaceCulling(true).polygonOffset(true)
                .transparency(Transparency.CRUMBLING).writeMask(WriteMask.COLOR).useOverlay(false).useLight(false)
                .ambientOcclusion(false).cardinalLightingMode(CardinalLightingMode.OFF).build();
    }
}
