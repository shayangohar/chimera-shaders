// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// The overlay's material and its one draw per instance follow Flywheel's CommonCrumbling and
// InstancedDrawManager, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.backend.Engine;
import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.api.material.Material;
import dev.engine_room.flywheel.api.material.Transparency;
import dev.engine_room.flywheel.api.material.WriteMask;
import dev.engine_room.flywheel.lib.material.CutoutShaders;
import dev.engine_room.flywheel.lib.material.FogShaders;
import dev.engine_room.flywheel.lib.material.SimpleMaterial;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.resources.ResourceLocation;

/** The block-breaking overlay over instances: each broken instance's meshes again, in the overlay's material. */
final class Crumbling {
    private Crumbling() {
    }

    /**
     * The overlay's draws for {@code blocks}, their values written after the listed draws' in {@code slot}; no
     * more than the slot has room for.
     *
     * @param pack whether a shader pack's program draws them: it samples the overlay where the material's texture
     *             would be
     */
    static List<DrawCall> calls(FlywheelEngine.Frame frame, List<Engine.CrumblingBlock> blocks, SlotData<?> slot,
                                boolean pack) {
        List<DrawCall> calls = new ArrayList<>();
        for (Engine.CrumblingBlock block : blocks) {
            ResourceLocation stage = ModelBakery.BREAKING_LOCATIONS.get(block.progress());
            for (Instance instance : block.instances()) {
                // an instance hidden or added since the last frame has no place in the frame's copy
                if (!(instance.handle() instanceof Handle<?> handle)
                        || !(handle.state instanceof PackedInstancer<?> instancer)
                        || handle.index < 0 || handle.index >= instancer.packedCount()) {
                    continue;
                }
                for (InstancedDraw draw : frame.draws()) {
                    if (draw.instancer != instancer || !draw.mesh.drawable()) continue;
                    if (calls.size() == SlotData.EXTRA_DRAWS) return calls;
                    Material material = material(draw.material);
                    int at = frame.draws().size() + calls.size();
                    draw.writeUniform(slot.drawAddress(at), material);
                    calls.add(new DrawCall(at, draw,
                            ProgramKey.of(instancer.key.type(), material, ProgramKey.Context.CRUMBLING), material,
                            pack ? stage : draw.material.texture(), stage, handle.index, 1));
                }
            }
        }
        return calls;
    }

    /** {@code base} as the overlay draws it: blended over what is there, a little in front, colour only. */
    static Material material(Material base) {
        return SimpleMaterial.builderOf(base).fog(FogShaders.NONE).cutout(CutoutShaders.ONE_TENTH)
                .polygonOffset(true).transparency(Transparency.CRUMBLING).writeMask(WriteMask.COLOR)
                .useOverlay(false).useLight(false).build();
    }
}
