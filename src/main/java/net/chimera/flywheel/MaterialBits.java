// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's MaterialEncoder and MaterialRenderState, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.material.Material;
import java.util.Comparator;

/** A material as the shaders read it, and the order that keeps like materials together. */
final class MaterialBits {
    /** Draws that can share a pipeline and a texture sort next to each other. */
    static final Comparator<Material> ORDER = Comparator
            .comparing(Material::transparency)
            .thenComparing(material -> material.light().source())
            .thenComparing(material -> material.cutout().source())
            .thenComparing(material -> material.shaders().fragmentSource())
            .thenComparing(material -> material.shaders().vertexSource())
            .thenComparing(Material::texture)
            .thenComparing(Material::blur)
            .thenComparing(Material::mipmap)
            .thenComparing(Material::backfaceCulling)
            .thenComparing(Material::polygonOffset)
            .thenComparing(Material::depthTest)
            .thenComparing(Material::writeMask);

    private MaterialBits() {
    }

    /**
     * The properties in the layout Flywheel's packed_material.glsl unpacks, low bit first: blur, mipmap, backface
     * culling, polygon offset, depth test (4 bits), transparency (3), write mask (2), overlay, light, cardinal
     * lighting mode (2), ambient occlusion.
     */
    static int pack(Material material) {
        int bits = 0;
        if (material.blur()) bits |= 1;
        if (material.mipmap()) bits |= 1 << 1;
        if (material.backfaceCulling()) bits |= 1 << 2;
        if (material.polygonOffset()) bits |= 1 << 3;
        bits |= material.depthTest().ordinal() << 4;
        bits |= material.transparency().ordinal() << 8;
        bits |= material.writeMask().ordinal() << 11;
        if (material.useOverlay()) bits |= 1 << 13;
        if (material.useLight()) bits |= 1 << 14;
        bits |= material.cardinalLightingMode().ordinal() << 15;
        if (material.ambientOcclusion()) bits |= 1 << 17;
        return bits;
    }

    /** Whether nothing a draw reads is null; mods hand over half-built materials. */
    static boolean complete(Material material) {
        return material != null && material.shaders() != null && material.shaders().vertexSource() != null
                && material.shaders().fragmentSource() != null && material.fog() != null
                && material.fog().source() != null && material.cutout() != null
                && material.cutout().source() != null && material.light() != null
                && material.light().source() != null && material.texture() != null
                && material.depthTest() != null && material.transparency() != null
                && material.writeMask() != null && material.cardinalLightingMode() != null;
    }
}
