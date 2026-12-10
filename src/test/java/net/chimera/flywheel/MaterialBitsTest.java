// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.engine_room.flywheel.api.material.CardinalLightingMode;
import dev.engine_room.flywheel.api.material.DepthTest;
import dev.engine_room.flywheel.api.material.Transparency;
import dev.engine_room.flywheel.api.material.WriteMask;
import dev.engine_room.flywheel.lib.material.SimpleMaterial;
import org.junit.jupiter.api.Test;

/** A material packs into the bits Flywheel's packed_material.glsl takes apart. */
final class MaterialBitsTest {
    @Test
    void everyPropertyHasItsBits() {
        SimpleMaterial.Builder plain = SimpleMaterial.builder().blur(false).mipmap(false).backfaceCulling(false)
                .polygonOffset(false).depthTest(DepthTest.OFF).transparency(Transparency.OPAQUE)
                .writeMask(WriteMask.COLOR_DEPTH).useOverlay(false).useLight(false)
                .cardinalLightingMode(CardinalLightingMode.OFF).ambientOcclusion(false);
        assertEquals(0, MaterialBits.pack(plain.build()));
        assertEquals(1, MaterialBits.pack(plain.blur(true).build()));
        assertEquals(1 << 1, MaterialBits.pack(plain.blur(false).mipmap(true).build()));
        assertEquals(1 << 2, MaterialBits.pack(plain.mipmap(false).backfaceCulling(true).build()));
        assertEquals(1 << 3, MaterialBits.pack(plain.backfaceCulling(false).polygonOffset(true).build()));
        assertEquals(8 << 4, MaterialBits.pack(plain.polygonOffset(false).depthTest(DepthTest.ALWAYS).build()));
        assertEquals(6 << 8, MaterialBits.pack(plain.depthTest(DepthTest.OFF)
                .transparency(Transparency.ORDER_INDEPENDENT).build()));
        assertEquals(2 << 11, MaterialBits.pack(plain.transparency(Transparency.OPAQUE)
                .writeMask(WriteMask.DEPTH).build()));
        assertEquals(1 << 13, MaterialBits.pack(plain.writeMask(WriteMask.COLOR_DEPTH).useOverlay(true).build()));
        assertEquals(1 << 14, MaterialBits.pack(plain.useOverlay(false).useLight(true).build()));
        assertEquals(2 << 15, MaterialBits.pack(plain.useLight(false)
                .cardinalLightingMode(CardinalLightingMode.ENTITY).build()));
        assertEquals(1 << 17, MaterialBits.pack(plain.cardinalLightingMode(CardinalLightingMode.OFF)
                .ambientOcclusion(true).build()));
    }

    @Test
    void aHalfBuiltMaterialIsNotComplete() {
        assertTrue(MaterialBits.complete(SimpleMaterial.builder().build()));
        assertFalse(MaterialBits.complete(null));
        assertFalse(MaterialBits.complete(SimpleMaterial.builder().texture(null).build()));
        assertFalse(MaterialBits.complete(SimpleMaterial.builder().fog(null).build()));
    }
}
