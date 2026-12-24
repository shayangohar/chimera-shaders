// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.instance.InstanceType;
import dev.engine_room.flywheel.api.material.Material;
import net.minecraft.resources.ResourceLocation;

/** What decides a program's shader text, Flywheel's settings aside: the instance type, five shaders and context. */
record ProgramKey(InstanceType<?> instance, ResourceLocation materialVertex, ResourceLocation materialFragment,
                  ResourceLocation fog, ResourceLocation cutout, ResourceLocation light, Context context) {
    /** Where the instances are drawn, in the level or an embedding, and whether as the block-breaking overlay. */
    enum Context {
        LEVEL, EMBEDDED, CRUMBLING, EMBEDDED_CRUMBLING;

        static Context of(boolean embedded, boolean crumbling) {
            if (embedded) return crumbling ? EMBEDDED_CRUMBLING : EMBEDDED;
            return crumbling ? CRUMBLING : LEVEL;
        }

        boolean embedded() {
            return this == EMBEDDED || this == EMBEDDED_CRUMBLING;
        }

        boolean crumbling() {
            return this == CRUMBLING || this == EMBEDDED_CRUMBLING;
        }
    }

    static ProgramKey of(InstanceType<?> instance, Material material, Context context) {
        return new ProgramKey(instance, material.shaders().vertexSource(), material.shaders().fragmentSource(),
                material.fog().source(), material.cutout().source(), material.light().source(), context);
    }
}
