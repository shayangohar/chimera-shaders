// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.chimera.render.shader.InstalledLanes;
import net.chimera.shaderpack.PackPipelines;
import net.chimera.shaderpack.ProgramImageBindingManifest;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The shadow pass and the rest of the level each read the tangent only through their own lanes. */
final class PackPipelineSetTangentTest {
    private static final ProgramImageBindingManifest NO_IMAGES = new ProgramImageBindingManifest(List.of());

    @Test
    void eachPassAsksOnlyItsOwnLanes() {
        PackPipelineSet set = new PackPipelineSet();
        assertFalse(set.readsTangent(false), "no lanes");
        assertFalse(set.readsTangent(true), "no lanes");

        set.entity = entity(false);
        set.shadowEntities = entity(true);
        assertFalse(set.readsTangent(false), "the shadow lane does not count outside the shadow pass");
        assertTrue(set.readsTangent(true));

        set.shadowEntities = entity(false);
        set.hand = new PackPipelines.PackHand(Map.of(DefaultVertexFormat.NEW_ENTITY, entity(true)));
        assertTrue(set.readsTangent(false), "a hand variant");
        assertFalse(set.readsTangent(true), "the hand does not count in the shadow pass");

        set.hand = null;
        set.particle = new PackPipelines.PackParticle(null, new int[0], "", "", null, NO_IMAGES, true);
        assertTrue(set.readsTangent(false), "a particle lane");

        InstalledLanes lanes = set.lanes(null);
        assertTrue(lanes.levelTangents(), "the level's answer reaches the level's component");
        assertFalse(lanes.shadowTangents(), "the shadow pass's answer reaches its own component");
    }

    private static PackPipelines.PackEntity entity(boolean readsTangent) {
        return new PackPipelines.PackEntity(null, new int[0], "", "", null, NO_IMAGES, readsTangent);
    }
}
