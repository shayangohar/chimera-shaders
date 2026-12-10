// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.instance.InstanceType;
import dev.engine_room.flywheel.api.material.Material;
import net.minecraft.resources.ResourceLocation;

/** Everything that decides a program's shader text: the instance type and the material's five shaders. */
record ProgramKey(InstanceType<?> instance, ResourceLocation materialVertex, ResourceLocation materialFragment,
                  ResourceLocation fog, ResourceLocation cutout, ResourceLocation light, Context context) {
    /** Where the instances are drawn. */
    enum Context {
        /** In the level. */
        LEVEL,
        /** In an embedding, whose transform applies after the instance's own. */
        EMBEDDED,
        /** As the block-breaking overlay. */
        CRUMBLING
    }

    static ProgramKey of(InstanceType<?> instance, Material material, Context context) {
        return new ProgramKey(instance, material.shaders().vertexSource(), material.shaders().fragmentSource(),
                material.fog().source(), material.cutout().source(), material.light().source(), context);
    }
}
