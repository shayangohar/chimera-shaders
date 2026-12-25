// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.render.vertex.TerrainFaces;
import net.vulkanmod.render.chunk.ChunkArea;
import net.vulkanmod.render.chunk.RenderSection;
import net.vulkanmod.render.chunk.util.AreaSetQueue;
import net.vulkanmod.render.chunk.util.StaticQueue;
import org.joml.FrustumIntersection;
import org.joml.Matrix4fc;

import java.util.ArrayList;
import java.util.List;

/**
 * The chunk sections the shadow pass draws, chosen from the light's view, since VulkanMod's queues are
 * culled from the camera. Shadow draws keep every face.
 */
public final class ShadowSectionQueue {
    private static final int SECTIONS_PER_AREA = 512;
    private static final ShadowSectionQueue INSTANCE = new ShadowSectionQueue();

    private final FrustumIntersection frustum = new FrustumIntersection();
    private AreaSetQueue areas;
    private StaticQueue<RenderSection>[] sections;
    /** Drawn by the caster pass. */
    private final List<RenderSection> blockEntitySections = new ArrayList<>();
    private boolean active;
    /** What chose the last fill's sections. */
    private ShadowCullingFrustum culling = ShadowCullingFrustum.none();
    private int keptSections;
    private RenderSection[] grid = {};
    /** The indices in a row of the columns a fill is looking through. */
    private int[] columns = {};

    private ShadowSectionQueue() {}

    public static boolean active() {
        return INSTANCE.active;
    }

    /** F3's count of sections kept of those that cast, as Iris's "Shadow info" shows it. */
    static String sectionCounts() {
        int casting = 0;
        for (RenderSection section : INSTANCE.grid) {
            if (casts(section)) casting++;
        }
        return INSTANCE.keptSections + "/" + casting;
    }

    /** As Iris takes block entities from its shadow-culled section list. Empty while inactive. */
    public static List<RenderSection> blockEntitySections() {
        return INSTANCE.active ? INSTANCE.blockEntitySections : List.of();
    }

    /**
     * What the last fill left out, for the GPU timer.
     *
     * @param sections with terrain, that Iris would draw
     * @param drawn    of those
     * @param quads    opaque, in the drawn sections
     * @param facing   of those, in groups that may face the light
     */
    record Tally(int sections, int drawn, long quads, long facing) {}

    /** Counts the last fill against what {@code uncut} keeps, drawn with a {@code mask} of face groups. */
    static Tally tally(ShadowCullingFrustum uncut, int mask, double cameraX, double cameraY, double cameraZ) {
        int sections = 0;
        for (RenderSection section : INSTANCE.grid) {
            if (!section.isCompletelyEmpty() && kept(null, uncut, (float) (section.xOffset - cameraX),
                    (float) (section.yOffset - cameraY), (float) (section.zOffset - cameraZ))) sections++;
        }
        int drawn = 0;
        long quads = 0;
        long facing = 0;
        for (ChunkArea area : INSTANCE.areas.queue()) {
            for (RenderSection section : INSTANCE.sections[area.index]) {
                drawn++;
                int[] ends = section.getDrawParameters(TerrainLayers.OPAQUE) instanceof TerrainFaces.Upload upload
                        ? upload.chimera$faceEnds() : null;
                if (ends == null) continue;
                quads += ends[ends.length - 1];
                for (int group = 0; group < ends.length; group++) {
                    if ((mask & 1 << group) != 0) facing += ends[group] - (group == 0 ? 0 : ends[group - 1]);
                }
            }
        }
        return new Tally(sections, drawn, quads, facing);
    }

    /** The frustum the sections were chosen with, for casters that have none in the grid. */
    static ShadowCullingFrustum culling() {
        return INSTANCE.culling;
    }

    public static AreaSetQueue areas() {
        return INSTANCE.areas;
    }

    public static StaticQueue<RenderSection> sections(ChunkArea area) {
        return INSTANCE.sections[area.index];
    }

    /**
     * Returns false, leaving the camera queues in use, when no section grid exists yet. {@code lightVolume} is
     * camera-relative and bounds only the host's own shadow; packs pass null, since Iris tests no projection
     * volume and most packs scale shadow clip depth, so casters past the ortho's planes still land in the map.
     *
     * @param width the grid's sections along x and along z
     */
    static boolean begin(RenderSection[] grid, int width, int areaCount, Matrix4fc lightVolume,
                         ShadowCullingFrustum culling, double cameraX, double cameraY, double cameraZ) {
        long since = TerrainCpu.now();
        boolean filled = INSTANCE.fill(grid, width, areaCount, lightVolume, culling, cameraX, cameraY, cameraZ);
        TerrainCpu.choseSections(since);
        return filled;
    }

    static void end() {
        INSTANCE.active = false;
        INSTANCE.blockEntitySections.clear();
    }

    /** StaticQueue.clear keeps its slots, so without this the last world's sections and level would stay reachable. */
    static void release() {
        end();
        INSTANCE.areas = null;
        INSTANCE.sections = null;
        INSTANCE.grid = new RenderSection[0];
    }

    private boolean fill(RenderSection[] grid, int width, int areaCount, Matrix4fc lightVolume,
                         ShadowCullingFrustum culling, double cameraX, double cameraY, double cameraZ) {
        this.active = false;
        this.culling = culling;
        this.blockEntitySections.clear();
        this.keptSections = 0;
        if (grid == null || grid.length == 0 || areaCount <= 0) return false;
        this.grid = grid;
        resetQueues(areaCount);

        FrustumIntersection volume = lightVolume == null ? null : this.frustum.set(lightVolume);
        int height = grid.length / (width * width);
        for (int slab = 0; slab < grid.length; slab += width * height) {
            int reached = columns(grid, slab, width, height, culling, cameraX, cameraY, cameraZ);
            for (int row = slab; row < slab + width * height; row += width) {
                for (int i = 0; i < reached; i++) {
                    RenderSection section = grid[row + this.columns[i]];
                    if (casts(section) && kept(volume, culling, (float) (section.xOffset - cameraX),
                            (float) (section.yOffset - cameraY), (float) (section.zOffset - cameraZ))) keep(section);
                }
            }
        }
        this.active = true;
        return true;
    }

    /** A chest alone bakes no geometry, so its section is empty but still casts. */
    private static boolean casts(RenderSection section) {
        return (!section.isCompletelyEmpty() || section.containsBlockEntities()) && section.getChunkArea() != null;
    }

    private void keep(RenderSection section) {
        this.keptSections++;
        if (section.containsBlockEntities()) this.blockEntitySections.add(section);
        if (!section.isCompletelyEmpty()) enqueue(section.getChunkArea(), section);
    }

    /**
     * Fills {@link #columns} with those of the slab of equal z at {@code slab} that {@code culling} reaches, and
     * returns how many. Most of a far grid is outside, and its sections are never read.
     */
    private int columns(RenderSection[] grid, int slab, int width, int height, ShadowCullingFrustum culling,
                        double cameraX, double cameraY, double cameraZ) {
        if (this.columns.length < width) this.columns = new int[width];
        float m = ShadowCullingFrustum.SECTION_MARGIN;
        float minY = (float) (grid[slab].yOffset - cameraY);
        float maxY = (float) (grid[slab + (height - 1) * width].yOffset - cameraY);
        float z = (float) (grid[slab].zOffset - cameraZ);
        int count = 0;
        for (int column = 0; column < width; column++) {
            // the first slab's, so that a slab out of reach stays unread
            float x = (float) (grid[column].xOffset - cameraX);
            if (culling.visible(x - m, minY - m, z - m, x + 16.0F + m, maxY + 16.0F + m, z + 16.0F + m)) {
                this.columns[count++] = column;
            }
        }
        return count;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void resetQueues(int areaCount) {
        if (this.areas == null || this.areas.size() != areaCount) {
            this.areas = new AreaSetQueue(areaCount);
            this.sections = new StaticQueue[areaCount];
        } else {
            for (var iterator = this.areas.iterator(); iterator.hasNext(); ) {
                this.sections[iterator.next().index].clear();
            }
            this.areas.clear();
        }
    }

    /** The section origin is camera-relative. */
    static boolean kept(FrustumIntersection lightVolume, ShadowCullingFrustum culling, float x, float y, float z) {
        // block models reach out of their section
        float m = ShadowCullingFrustum.SECTION_MARGIN;
        float minX = x - m, minY = y - m, minZ = z - m;
        float maxX = x + 16.0f + m, maxY = y + 16.0f + m, maxZ = z + 16.0f + m;
        return culling.forced(minX, minY, minZ, maxX, maxY, maxZ)
                || ((lightVolume == null || lightVolume.testAab(x, y, z, x + 16.0f, y + 16.0f, z + 16.0f))
                && culling.visible(minX, minY, minZ, maxX, maxY, maxZ));
    }

    private void enqueue(ChunkArea area, RenderSection section) {
        StaticQueue<RenderSection> queue = this.sections[area.index];
        if (queue == null) {
            queue = new StaticQueue<>(SECTIONS_PER_AREA);
            this.sections[area.index] = queue;
        }
        this.areas.add(area);
        queue.add(section);
    }
}
