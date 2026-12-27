// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.chimera.render.shader.ChimeraEntityBridge.Family;
import net.chimera.render.vertex.ChimeraVertexFormats;
import net.chimera.shaderpack.FamilyAdapterRegistry;
import net.chimera.shaderpack.ObjectMotionScope;
import net.chimera.shaderpack.PackPipelines;
import net.chimera.shaderpack.WorldJitter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static net.chimera.render.vertex.ChimeraVertexFormats.EXTENDED_BLOCK;
import static net.chimera.render.vertex.ChimeraVertexFormats.EXTENDED_ENTITY;
import static net.chimera.render.vertex.ChimeraVertexFormats.EXTENDED_GLYPH;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A pack loaded for DLSS draws each family vertex's move in the world, but not the shadow pass or the hand. */
final class MotionLanesTest {
    /** Each family lane's program, whose stage picks the format its pipeline builds on. */
    private static final Map<Family, String> PROGRAMS = Map.ofEntries(
            Map.entry(Family.ENTITY, "gbuffers_entities"),
            Map.entry(Family.ENTITY_TRANSLUCENT, "gbuffers_entities_translucent"),
            Map.entry(Family.SPIDER_EYES, "gbuffers_spidereyes"),
            Map.entry(Family.BLOCK, "gbuffers_block"),
            Map.entry(Family.BLOCK_TRANSLUCENT, "gbuffers_block_translucent"),
            Map.entry(Family.MOVING_BLOCK, "gbuffers_block"),
            Map.entry(Family.DAMAGED_BLOCK, "gbuffers_damagedblock"),
            Map.entry(Family.BEACON_BEAM, "gbuffers_beaconbeam"),
            Map.entry(Family.HAND, "gbuffers_hand"),
            Map.entry(Family.HAND_WATER, "gbuffers_hand_water"),
            Map.entry(Family.SHADOW_ENTITIES, "shadow_entities"),
            Map.entry(Family.SHADOW_BLOCK, "shadow_block"));

    @AfterEach
    void uninstall() {
        ChimeraEntityBridge.install(null);
    }

    @Test
    void worldLanesWriteTheMoveAndShadowLanesDoNot() {
        install(true);
        assertSame(moving(EXTENDED_ENTITY), widened(Family.ENTITY, DefaultVertexFormat.NEW_ENTITY));
        assertSame(EXTENDED_GLYPH, widened(Family.HAND, DefaultVertexFormat.POSITION_COLOR_TEX_LIGHTMAP));
        assertSame(moving(EXTENDED_BLOCK), widened(Family.MOVING_BLOCK, DefaultVertexFormat.BLOCK));
        assertSame(EXTENDED_BLOCK, widened(Family.BEACON_BEAM, DefaultVertexFormat.BLOCK), "its UV scrolls");
        assertSame(EXTENDED_BLOCK, widened(Family.DAMAGED_BLOCK, DefaultVertexFormat.BLOCK), "no depth");
        assertSame(EXTENDED_BLOCK, widened(Family.TERRAIN_BATCH, DefaultVertexFormat.BLOCK), "a mod's own batch");
        assertSame(EXTENDED_BLOCK, widened(Family.WATER_BATCH, DefaultVertexFormat.BLOCK));
        assertSame(EXTENDED_ENTITY, widened(Family.SPIDER_EYES, DefaultVertexFormat.NEW_ENTITY), "no depth");
        assertSame(EXTENDED_ENTITY, widened(Family.SHADOW_ENTITIES, DefaultVertexFormat.NEW_ENTITY));
        assertSame(EXTENDED_BLOCK, widened(Family.SHADOW_BLOCK, DefaultVertexFormat.BLOCK));
        assertSame(DefaultVertexFormat.PARTICLE, widened(Family.PARTICLE, DefaultVertexFormat.PARTICLE));
        install(false);
        assertSame(EXTENDED_ENTITY, widened(Family.ENTITY, DefaultVertexFormat.NEW_ENTITY));
    }

    /** The pipelines are built on the formats the lanes write. */
    @Test
    void worldProgramsBuildOnTheMoveWhenTheLoadWritesMotion() {
        boolean jitter = WorldJitter.enabled();
        try {
            // Frame Generation alone loads without the jitter
            WorldJitter.setEnabled(false);
            ObjectMotionScope.set(true, true);
            assertSame(moving(EXTENDED_ENTITY), drawn(EXTENDED_ENTITY, "gbuffers_entities"));
            assertSame(EXTENDED_GLYPH, drawn(EXTENDED_GLYPH, "gbuffers_hand"));
            assertSame(EXTENDED_ENTITY, drawn(EXTENDED_ENTITY, "shadow_entities"));
            assertSame(EXTENDED_ENTITY, drawn(EXTENDED_ENTITY, "gbuffers_spidereyes"));
            assertSame(DefaultVertexFormat.PARTICLE, drawn(DefaultVertexFormat.PARTICLE, "gbuffers_weather"),
                    "weather's layout");
            assertSame(ChimeraVertexFormats.MOVING_PARTICLE, PackPipelines.particleFormat());
            assertTrue(PackPipelines.drawsTerrainMotion());
            ObjectMotionScope.set(true, false);
            assertSame(moving(EXTENDED_ENTITY), drawn(EXTENDED_ENTITY, "gbuffers_entities"), "mobs and items only");
            assertFalse(PackPipelines.drawsTerrainMotion());
            ObjectMotionScope.set(false, false);
            assertSame(EXTENDED_ENTITY, drawn(EXTENDED_ENTITY, "gbuffers_entities"),
                    "the player turned it off, or neither DLSS nor Frame Generation runs");
            assertSame(DefaultVertexFormat.PARTICLE, PackPipelines.particleFormat());
            assertFalse(PackPipelines.drawsTerrainMotion());
        } finally {
            WorldJitter.setEnabled(jitter);
            ObjectMotionScope.set(false, false);
        }
    }

    /** A lane writing another layout than its pipeline reads would draw garbage. */
    @Test
    void eachLaneWritesTheLayoutItsProgramBuildsOn() {
        try {
            for (boolean motion : new boolean[] {true, false}) {
                ObjectMotionScope.set(motion, motion);
                install(motion);
                for (Family family : Family.values()) {
                    VertexFormat written = widened(family, DefaultVertexFormat.NEW_ENTITY);
                    String program = PROGRAMS.get(family);
                    VertexFormat built = program == null ? DefaultVertexFormat.NEW_ENTITY
                            : drawn(EXTENDED_ENTITY, program);
                    assertSame(built, written, family + (motion ? " writing motion" : ""));
                }
            }
        } finally {
            ObjectMotionScope.set(false, false);
        }
    }

    /** A mod's sheet left on the host layout must not reach a pipeline reading the move. */
    @Test
    void particleLanesTakeOnlyTheLayoutTheyRead() {
        install(true);
        assertTrue(ChimeraEntityBridge.particleLayout(ChimeraVertexFormats.MOVING_PARTICLE));
        assertFalse(ChimeraEntityBridge.particleLayout(DefaultVertexFormat.PARTICLE));
        install(false);
        assertTrue(ChimeraEntityBridge.particleLayout(DefaultVertexFormat.PARTICLE));
        assertFalse(ChimeraEntityBridge.particleLayout(ChimeraVertexFormats.MOVING_PARTICLE));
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

    /** The format {@code program}'s pipeline builds {@code layout} on. */
    private static VertexFormat drawn(VertexFormat layout, String program) {
        return PackPipelines.drawnFormat(layout, FamilyAdapterRegistry.stageFor(program),
                FamilyAdapterRegistry.forProgram(program).family());
    }

    private static VertexFormat moving(VertexFormat family) {
        return ChimeraVertexFormats.family(family, true);
    }
}
