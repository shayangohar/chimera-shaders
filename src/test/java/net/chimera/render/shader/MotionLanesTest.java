// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.chimera.render.shader.ChimeraEntityBridge.Family;
import net.chimera.render.vertex.ChimeraVertexFormats;
import net.chimera.shaderpack.PackPipelines;
import net.chimera.shaderpack.UniformRegistry.Stage;
import net.chimera.shaderpack.WorldJitter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static net.chimera.render.vertex.ChimeraVertexFormats.EXTENDED_BLOCK;
import static net.chimera.render.vertex.ChimeraVertexFormats.EXTENDED_ENTITY;
import static net.chimera.render.vertex.ChimeraVertexFormats.EXTENDED_GLYPH;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/** A pack loaded for DLSS draws each family vertex's move everywhere but the shadow pass. */
final class MotionLanesTest {
    @AfterEach
    void uninstall() {
        ChimeraEntityBridge.install(null);
    }

    @Test
    void worldLanesWriteTheMoveAndShadowLanesDoNot() {
        install(true);
        assertSame(moving(EXTENDED_ENTITY), widened(Family.ENTITY, DefaultVertexFormat.NEW_ENTITY));
        assertSame(moving(EXTENDED_GLYPH), widened(Family.HAND, DefaultVertexFormat.POSITION_COLOR_TEX_LIGHTMAP));
        assertSame(moving(EXTENDED_BLOCK), widened(Family.BEACON_BEAM, DefaultVertexFormat.BLOCK));
        assertSame(EXTENDED_ENTITY, widened(Family.SHADOW_ENTITIES, DefaultVertexFormat.NEW_ENTITY));
        assertSame(EXTENDED_BLOCK, widened(Family.SHADOW_BLOCK, DefaultVertexFormat.BLOCK));
        assertSame(DefaultVertexFormat.PARTICLE, widened(Family.PARTICLE, DefaultVertexFormat.PARTICLE));
        install(false);
        assertSame(EXTENDED_ENTITY, widened(Family.ENTITY, DefaultVertexFormat.NEW_ENTITY));
    }

    /** The pipelines are built on the formats the lanes write. */
    @Test
    void worldProgramsBuildOnTheMoveWhenTheLoadJitters() {
        boolean jitter = WorldJitter.enabled();
        try {
            WorldJitter.setEnabled(true);
            assertSame(moving(EXTENDED_ENTITY), PackPipelines.drawnFormat(EXTENDED_ENTITY, Stage.ENTITY));
            assertSame(moving(EXTENDED_GLYPH), PackPipelines.drawnFormat(EXTENDED_GLYPH, Stage.HAND));
            assertSame(EXTENDED_ENTITY, PackPipelines.drawnFormat(EXTENDED_ENTITY, Stage.SHADOW_ENTITY));
            assertSame(DefaultVertexFormat.PARTICLE,
                    PackPipelines.drawnFormat(DefaultVertexFormat.PARTICLE, Stage.PARTICLE));
            WorldJitter.setEnabled(false);
            assertSame(EXTENDED_ENTITY, PackPipelines.drawnFormat(EXTENDED_ENTITY, Stage.ENTITY));
        } finally {
            WorldJitter.setEnabled(jitter);
        }
    }

    @Test
    void theOwnerIsTheInnermostEntityOrBlockEntity() {
        install(true);
        ChimeraEntityBridge.setEnabled(true);
        Object chest = new Object();
        Object item = new Object();
        ChimeraEntityBridge.beginWorldWindow();
        ChimeraEntityBridge.beginBlockEntity(0, chest);
        ChimeraEntityBridge.beginEntity("minecraft:item", item);
        assertSame(item, ChimeraEntityBridge.currentOwner());
        ChimeraEntityBridge.endContext();
        assertSame(chest, ChimeraEntityBridge.currentOwner());
        ChimeraEntityBridge.endContext();
        assertNull(ChimeraEntityBridge.currentOwner());
        ChimeraEntityBridge.beginEntity("minecraft:zombie", item);
        ChimeraEntityBridge.beginWorldWindow();
        assertNull(ChimeraEntityBridge.currentOwner(), "a new world window starts outside every owner");
        ChimeraEntityBridge.endWorldWindow();
    }

    /** A hand program alone counts as a lane, so the bridge installs without pipelines. */
    private static void install(boolean motion) {
        ChimeraEntityBridge.install(new InstalledLanes(null, null, null, null, null, null, null, null, null, null,
                new PackPipelines.PackHand(Map.of()), null, null, null, Map.of(), null, null, null, null, true, true,
                motion));
    }

    private static VertexFormat widened(Family family, VertexFormat host) {
        return ChimeraEntityBridge.widenedFormat(family, host);
    }

    private static VertexFormat moving(VertexFormat family) {
        return ChimeraVertexFormats.family(family, true);
    }
}
