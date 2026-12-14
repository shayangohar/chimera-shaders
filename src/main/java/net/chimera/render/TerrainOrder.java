// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.shaderpack.BetweenStages;
import net.chimera.shaderpack.PackBlendPlan;
import net.chimera.shaderpack.PackPlan;
import net.vulkanmod.render.chunk.ChunkArea;
import net.vulkanmod.render.chunk.RenderSection;
import net.vulkanmod.render.chunk.util.AreaSetQueue;
import net.vulkanmod.render.chunk.util.StaticQueue;

/** Render-thread scratch for the opaque terrain trial. Neither host queue may change under later passes. */
public final class TerrainOrder {
    private static final int LOOK_BACK = 16;
    private static TerrainOrder active;
    private AreaSetQueue areas;
    private final StaticQueue<RenderSection> sections = new StaticQueue<>(512);
    private int[] order = new int[512];
    private double[] keys = new double[512];
    private int[] xs = new int[512], ys = new int[512], zs = new int[512];
    private double cameraX, cameraY, cameraZ;
    int moves;

    /** Keep the host order for terrain with programmable depth, extra geometry, blending or storage access. */
    static boolean eligible(PackPlan plan) {
        if (plan == null) return false;
        String name = "gbuffers_terrain";
        var program = plan.program(name);
        if (program == null || !plan.shouldAttempt(name) || program.convertedFragment() == null) return false;
        var resources = plan.advancedResources();
        return resources.storageBuffers(name).isEmpty() && resources.graphicsImages(name).isEmpty()
                && program.betweenStages().equals(BetweenStages.NONE)
                && !program.convertedFragment().contains("gl_FragDepth") && opaque(program.blendPlan());
    }

    static boolean opaque(PackBlendPlan blend) {
        return (blend.program() == null || !blend.program().enabled())
                && blend.buffers().values().stream().noneMatch(PackBlendPlan.Mode::enabled);
    }

    void begin(double x, double y, double z) {
        cameraX = x;
        cameraY = y;
        cameraZ = z;
        moves = 0;
        active = this;
    }

    static void end() {
        active = null;
    }

    public static AreaSetQueue areas(AreaSetQueue source) {
        return active == null ? source : active.orderAreas(source);
    }

    public static StaticQueue<RenderSection> sections(StaticQueue<RenderSection> source) {
        return active == null ? source : active.orderSections(source);
    }

    private AreaSetQueue orderAreas(AreaSetQueue source) {
        var queue = source.queue();
        int count = queue.size();
        if (count < 2) return source;
        if (areas == null || areas.size() < source.size()) areas = new AreaSetQueue(source.size());
        if (count > order.length) {
            order = new int[count];
            keys = new double[count];
            xs = new int[count];
            ys = new int[count];
            zs = new int[count];
        }
        for (int i = 0; i < count; i++) {
            var origin = queue.get(i).getPosition();
            insert(i, origin.x, origin.y, origin.z, 128);
        }
        areas.clear();
        for (int i = 0; i < count; i++) areas.add(queue.get(index(i)));
        return areas;
    }

    private StaticQueue<RenderSection> orderSections(StaticQueue<RenderSection> source) {
        int count = source.size();
        if (count < 2) return source;
        for (int i = 0; i < count; i++) {
            var section = source.get(i);
            insert(i, section.xOffset, section.yOffset, section.zOffset, 16);
        }
        sections.clear();
        for (int i = 0; i < count; i++) sections.add(source.get(index(i)));
        return sections;
    }

    /** Bounded stable insertion into Reforged's breadth-first order. Never cross a touching box or a tie. */
    void insert(int i, int x, int y, int z, int size) {
        xs[i] = x;
        ys[i] = y;
        zs[i] = z;
        double dx = x + size / 2 - cameraX;
        double dy = y + size / 2 - cameraY;
        double dz = z + size / 2 - cameraZ;
        keys[i] = dx * dx + dy * dy + dz * dz;
        int at = i;
        while (at > 0 && i - at < LOOK_BACK) {
            int prev = order[at - 1];
            if (keys[prev] <= keys[i]) break;
            if (Math.abs(x - xs[prev]) <= size && Math.abs(y - ys[prev]) <= size
                    && Math.abs(z - zs[prev]) <= size) break;
            order[at--] = prev;
        }
        if (at != i) moves++;
        order[at] = i;
    }

    int index(int i) {
        return order[i];
    }
}
