// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.chimera.render.vertex.TerrainFaces;
import net.chimera.shaderpack.ShadowCullingPlan;
import net.vulkanmod.render.PipelineManager;
import net.vulkanmod.render.chunk.ChunkArea;
import net.vulkanmod.render.chunk.RenderSection;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3i;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which chunk sections the shadow pass draws. */
final class ShadowSectionQueueTest {
    private static final int WIDTH = 17;
    private static final int HEIGHT = 12;
    private static final int AREAS = 32;

    /**
     * Iris culls shadow casters without the projection volume (ShadowRenderer.createShadowFrustum), and
     * a pack may scale clip depth, so sections past the ortho's depth planes still cast. Only the host's
     * own shadow keeps the light-volume bound.
     */
    @Test
    void aPackShadowKeepsCastersPastTheOrthoDepthPlanes() {
        Matrix4f projection = new Matrix4f().setOrtho(-160.0F, 160.0F, -160.0F, 160.0F, -100.05F, 156.0F);
        Matrix4f overhead = new Matrix4f().lookAt(0.0F, 0.0F, 0.0F, 0.0F, -1.0F, 0.0F, 0.0F, 0.0F, -1.0F);
        FrustumIntersection hostVolume = new FrustumIntersection(new Matrix4f(projection).mul(overhead));
        ShadowCullingFrustum box = new ShadowCullingFrustum(
                new ShadowCullingPlan.Culler(ShadowCullingPlan.Mode.DISTANCE, 256.0, 0.0),
                new Matrix4f(), new Vector3f(0.0F, 1.0F, 0.0F));

        assertTrue(ShadowSectionQueue.kept(null, box, 0.0F, -180.0F, 0.0F), "a section past the far plane casts");
        assertTrue(ShadowSectionQueue.kept(null, box, 0.0F, 120.0F, 0.0F), "a section past the near plane casts");
        assertFalse(ShadowSectionQueue.kept(null, box, 0.0F, -300.0F, 0.0F), "the BoxCuller still bounds it");

        assertFalse(ShadowSectionQueue.kept(hostVolume, box, 0.0F, -180.0F, 0.0F), "the host shadow stops at far");
        assertFalse(ShadowSectionQueue.kept(hostVolume, box, 0.0F, 120.0F, 0.0F), "and at near");
        assertTrue(ShadowSectionQueue.kept(hostVolume, box, 0.0F, -40.0F, 0.0F), "a section inside casts in both");
    }

    /** Every section the culling keeps is queued in the grid's order, wherever its columns wrap round. */
    @Test
    void skippingColumnsLosesNoSectionAndKeepsTheirOrder() {
        Random random = new Random(7);
        for (int trial = 0; trial < 60; trial++) {
            RenderSection[] grid = grid(random);
            double x = (random.nextDouble() - 0.5) * 200;
            double y = (random.nextDouble() - 0.3) * 400;
            double z = (random.nextDouble() - 0.5) * 200;
            var mode = ShadowCullingPlan.Mode.values()[trial % 4];
            double box = trial % 8 < 4 ? 40 + random.nextInt(60) : Double.POSITIVE_INFINITY;
            var culling = new ShadowCullingFrustum(new ShadowCullingPlan.Culler(mode, box, 24),
                    new Matrix4f().perspective(1.2F, 1.7F, 0.05F, 600).rotateX(random.nextFloat() - 0.5F)
                            .rotateY(random.nextFloat() * 6),
                    new Vector3f(random.nextFloat() - 0.5F, random.nextFloat(), random.nextFloat() - 0.5F).normalize());
            Map<ChunkArea, List<RenderSection>> kept = new LinkedHashMap<>();
            List<RenderSection> chests = new ArrayList<>();
            int casting = 0;
            int count = 0;
            for (RenderSection section : grid) {
                if (section.isCompletelyEmpty() && !section.containsBlockEntities()) continue;
                casting++;
                if (!ShadowSectionQueue.kept(null, culling, (float) (section.xOffset - x),
                        (float) (section.yOffset - y), (float) (section.zOffset - z))) continue;
                count++;
                if (section.containsBlockEntities()) chests.add(section);
                if (!section.isCompletelyEmpty()) {
                    kept.computeIfAbsent(section.getChunkArea(), area -> new ArrayList<>()).add(section);
                }
            }

            assertTrue(ShadowSectionQueue.begin(grid, WIDTH, AREAS, null, culling, x, y, z));
            Map<ChunkArea, List<RenderSection>> queued = new LinkedHashMap<>();
            for (ChunkArea area : ShadowSectionQueue.areas().queue()) {
                List<RenderSection> sections = new ArrayList<>();
                ShadowSectionQueue.sections(area).forEach(sections::add);
                queued.put(area, sections);
            }
            assertEquals(List.copyOf(kept.entrySet()), List.copyOf(queued.entrySet()));
            assertEquals(chests, ShadowSectionQueue.blockEntitySections());
            assertEquals(count + "/" + casting, ShadowSectionQueue.sectionCounts());
            int drawn = kept.values().stream().mapToInt(List::size).sum();
            int all = (int) Arrays.stream(grid).filter(section -> !section.isCompletelyEmpty()).count();
            assertEquals(new ShadowSectionQueue.Tally(all, drawn, 0, 0),
                    ShadowSectionQueue.tally(ShadowCullingFrustum.none(), TerrainFaces.ALL, x, y, z));
        }
        ShadowSectionQueue.release();
    }

    /** VulkanMod's grid around the origin, its x and z wrapped, with a third of its sections empty. */
    private static RenderSection[] grid(Random random) {
        if (PipelineManager.TERRAIN_VERTEX_FORMAT == null) {
            PipelineManager.TERRAIN_VERTEX_FORMAT = DefaultVertexFormat.BLOCK;
        }
        ChunkArea[] areas = new ChunkArea[AREAS];
        for (int i = 0; i < AREAS; i++) areas[i] = new ChunkArea(i, new Vector3i(), 0);
        RenderSection[] grid = new RenderSection[WIDTH * HEIGHT * WIDTH];
        int first = random.nextInt(WIDTH) - WIDTH;
        for (int i = 0; i < grid.length; i++) {
            int x = first + Math.floorMod(i % WIDTH - first, WIDTH);
            int y = i / WIDTH % HEIGHT;
            int z = first + Math.floorMod(i / WIDTH / HEIGHT - first, WIDTH);
            grid[i] = new RenderSection(i, x * 16, y * 16 - 64, z * 16);
            grid[i].setChunkArea(areas[(y / 8 * 4 + (z - first) / 8) * 4 + (x - first) / 8]);
            grid[i].setCompletelyEmpty(random.nextInt(3) == 0);
            grid[i].setContainsBlockEntities(random.nextInt(9) == 0);
        }
        return grid;
    }

    /**
     * Iris's renderPlayerEntity, for shadowPlayer without shadowEntities: passengers, vehicle, then the
     * player, even an invisible one; nothing for a spectator or a player outside the frustum.
     */
    @Test
    void thePlayerOnlyPathDrawsAsIrisDoes() {
        assertEquals(List.of("parrot", "boat", "player"),
                ChimeraShadowCasters.playerCasters(true, "player", List.of("parrot"), "boat"));
        assertEquals(List.of("player"),
                ChimeraShadowCasters.playerCasters(true, "player", List.of(), null));
        assertTrue(ChimeraShadowCasters.playerCasters(false, "player", List.of("parrot"), "boat").isEmpty());
    }

    /**
     * VulkanMod's StaticQueue.clear keeps its slots, so the queues would hold the last world's sections,
     * and through them its level, after the player leaves it. A level change releases them.
     */
    @Test
    void aLevelChangeReleasesTheQueues() {
        ShadowSectionQueue.release();
        assertTrue(ShadowSectionQueue.areas() == null, "the area queues are dropped");
        assertFalse(ShadowSectionQueue.active(), "and the queue is inactive");
        assertTrue(ShadowSectionQueue.blockEntitySections().isEmpty());
    }
}
