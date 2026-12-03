// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.chimera.render.shader.HostLayoutLane;
import net.chimera.render.shader.InstalledLanes;
import net.chimera.shaderpack.PackPipelines;
import net.chimera.shaderpack.ProgramImageBindingManifest;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Each lane that reads the tangent turns it on in its own pass only: shadow* fields and shadow host lanes there. */
final class PackPipelineSetTangentTest {
    private static final ProgramImageBindingManifest NO_IMAGES = new ProgramImageBindingManifest(List.of());

    @Test
    void everyLaneCountsInItsOwnPass() throws IllegalAccessException {
        int lanes = 0;
        for (Field field : PackPipelineSet.class.getDeclaredFields()) {
            Object reader = reader(field.getType());
            if (reader == null) continue;
            PackPipelineSet set = new PackPipelineSet();
            field.setAccessible(true);
            field.set(set, reader);
            assertOnlyIn(set, field.getName().startsWith("shadow"), field.getName());
            lanes++;
        }
        assertEquals(17, lanes, "a new lane field needs a place in readsTangent");
        for (HostLayoutLane lane : HostLayoutLane.values()) {
            PackPipelineSet set = new PackPipelineSet();
            set.hostLayout.put(lane.family(), particle(true));
            assertOnlyIn(set, lane.pass() == HostLayoutLane.Pass.SHADOW, lane.name());
        }
    }

    @Test
    void lanesWithoutReadersComputeNoTangent() {
        PackPipelineSet set = new PackPipelineSet();
        assertFalse(set.readsTangent(false));
        assertFalse(set.readsTangent(true));
        set.entity = entity(false);
        set.shadowEntities = entity(false);
        set.particle = particle(false);
        assertFalse(set.readsTangent(false));
        assertFalse(set.readsTangent(true));
    }

    @Test
    void eachPassAnswerReachesItsOwnComponent() {
        PackPipelineSet set = new PackPipelineSet();
        set.entity = entity(true);
        set.shadowEntities = entity(false);
        InstalledLanes lanes = set.lanes(null);
        assertTrue(lanes.levelTangents());
        assertFalse(lanes.shadowTangents());
    }

    private static void assertOnlyIn(PackPipelineSet set, boolean shadow, String lane) {
        assertEquals(shadow, set.readsTangent(true), lane + " in the shadow pass");
        assertEquals(!shadow, set.readsTangent(false), lane + " in the level");
    }

    private static Object reader(Class<?> type) {
        if (type == PackPipelines.PackEntity.class) return entity(true);
        if (type == PackPipelines.PackParticle.class) return particle(true);
        if (type == PackPipelines.PackHand.class) {
            return new PackPipelines.PackHand(Map.of(DefaultVertexFormat.NEW_ENTITY, entity(true)));
        }
        return null;
    }

    private static PackPipelines.PackEntity entity(boolean readsTangent) {
        return new PackPipelines.PackEntity(null, new int[0], "", "", null, NO_IMAGES, readsTangent);
    }

    private static PackPipelines.PackParticle particle(boolean readsTangent) {
        return new PackPipelines.PackParticle(null, new int[0], "", "", null, NO_IMAGES, readsTangent);
    }
}
