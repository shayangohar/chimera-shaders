// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.instance.InstanceType;
import dev.engine_room.flywheel.api.material.Material;
import net.minecraft.resources.ResourceLocation;

/** What decides a program's shader text, Flywheel's settings aside: the instance type, five shaders and context. */
record ProgramKey(InstanceType<?> instance, ResourceLocation materialVertex, ResourceLocation materialFragment,
                  ResourceLocation fog, ResourceLocation cutout, ResourceLocation light, Context context) {
    /** Where the instances are drawn: in the level, in an embedding, or as the block-breaking overlay. */
    enum Context {
        LEVEL, EMBEDDED, CRUMBLING
    }

    static ProgramKey of(InstanceType<?> instance, Material material, Context context) {
        return new ProgramKey(instance, material.shaders().vertexSource(), material.shaders().fragmentSource(),
                material.fog().source(), material.cutout().source(), material.light().source(), context);
    }
}
