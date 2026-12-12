// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.engine_room.flywheel.api.material.Material;
import dev.engine_room.flywheel.api.material.Transparency;
import dev.engine_room.flywheel.lib.material.CutoutShaders;
import dev.engine_room.flywheel.lib.material.SimpleMaterial;
import net.chimera.render.shader.ChimeraEntityBridge.Family;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

/** Block geometry draws under a pack as Iris draws moving blocks. */
final class PackLanesTest {
    private static final Material SOLID = SimpleMaterial.builder().build();
    private static final Material GLASS = SimpleMaterial.builder().transparency(Transparency.ORDER_INDEPENDENT).build();
    private static final Material CHEST = SimpleMaterial.builder()
            .texture(ResourceLocation.withDefaultNamespace("textures/atlas/chest.png")).build();

    @Test
    void blockGeometryIsTestedAtATenthAsIrisTestsMovingBlocks() {
        assertTrue(PackLanes.blockGeometry(SOLID) && PackLanes.blockGeometry(GLASS));
        assertEquals(0.1F, PackLanes.alphaReference(Family.BLOCK, SOLID));
        assertEquals(0.1F, PackLanes.alphaReference(Family.BLOCK, GLASS));
        assertEquals(0.5F, PackLanes.alphaReference(Family.BLOCK,
                SimpleMaterial.builderOf(SOLID).cutout(CutoutShaders.HALF).build()));
        assertEquals(0.1F, PackLanes.alphaReference(Family.SHADOW_ENTITIES, SOLID), "a solid caster");
        assertEquals(0.0F, PackLanes.alphaReference(Family.SHADOW_ENTITIES, GLASS), "a see-through caster");
    }

    @Test
    void theTerrainLanesTestAsTerrainDoes() {
        assertEquals(0.0F, PackLanes.alphaReference(Family.TERRAIN, SOLID));
        assertEquals(0.0F, PackLanes.alphaReference(Family.WATER, GLASS));
        assertEquals(0.1F, PackLanes.alphaReference(Family.TERRAIN,
                SimpleMaterial.builderOf(SOLID).cutout(CutoutShaders.ONE_TENTH).build()), "a cutout block");
    }

    @Test
    void shadowTerrainCastsAsTerrainShadowsAre() {
        assertTrue(PackLanes.terrain(Family.SHADOW_TERRAIN));
        assertEquals(0.1F, PackLanes.alphaReference(Family.SHADOW_TERRAIN, SOLID), "the opaque and cutout layers");
        assertEquals(0.0F, PackLanes.alphaReference(Family.SHADOW_TERRAIN, GLASS), "the translucent layer");
    }

    @Test
    void anEntityModelKeepsItsOwnCutout() {
        assertFalse(PackLanes.blockGeometry(CHEST));
        assertEquals(0.0F, PackLanes.alphaReference(Family.BLOCK, CHEST));
    }
}
