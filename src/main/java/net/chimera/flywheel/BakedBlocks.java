// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import com.google.common.collect.MapMaker;
import dev.engine_room.flywheel.api.model.Mesh;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4fc;
import org.joml.Vector3f;

/**
 * The block each vertex of a baked mesh came from, as Colorwheel tags them for a pack's block.properties. Flywheel's
 * model baking reports the block it tessellates, each quad it writes and the mesh each buffer becomes
 * ({@code net.chimera.flywheel.mixin}). A mesh baked with no block, as partial models are, has none. Flywheel bakes
 * on its worker threads, each bake on one of them.
 */
public final class BakedBlocks {
    private static final ThreadLocal<Baking> BAKING = ThreadLocal.withInitial(Baking::new);
    /** By identity, and gone with the mesh. */
    private static final Map<Mesh, Runs> MESHES = new MapMaker().weakKeys().makeMap();

    private BakedBlocks() {
    }

    /** A run's block when there was none, as for a partial model. */
    static final int NONE = -1;

    /**
     * Consecutive vertices from one block: the vertex each run ends before, its block as the game numbers block
     * states ({@link #NONE} for none) and the block's centre in the mesh, three floats a run.
     */
    record Runs(int[] ends, int[] blocks, float[] centres) {
        int vertexCount() {
            return ends.length == 0 ? 0 : ends[ends.length - 1];
        }

        /** The run {@code vertex} is in. */
        int find(int vertex) {
            int found = Arrays.binarySearch(ends, vertex + 1);
            return found >= 0 ? found : -found - 1;
        }
    }

    /** A block's model is tessellated next, with {@code pose} placing the block; null when there is no block. */
    public static void begin(@Nullable BlockState block, Matrix4fc pose) {
        begin(block == null ? NONE : Block.getId(block), pose);
    }

    /** As {@link #begin(BlockState, Matrix4fc)}, with the block's number. */
    static void begin(int block, Matrix4fc pose) {
        Baking baking = BAKING.get();
        baking.block = block;
        baking.centre = block == NONE ? null : pose.transformPosition(0.5F, 0.5F, 0.5F, new Vector3f());
    }

    public static void end() {
        Baking baking = BAKING.get();
        baking.block = NONE;
        baking.centre = null;
    }

    /** {@code buffer} took {@code vertices} for the block being tessellated, if any. */
    public static void wrote(Object buffer, int vertices) {
        Baking baking = BAKING.get();
        baking.writing.computeIfAbsent(buffer, unused -> new RunsBuilder())
                .add(baking.block, baking.centre, vertices);
    }

    /** {@code buffer} is built; its runs wait for the mesh it becomes, if it held anything. */
    public static void built(Object buffer, boolean anything) {
        Baking baking = BAKING.get();
        RunsBuilder runs = baking.writing.remove(buffer);
        baking.built = anything && runs != null && runs.anyBlock() ? runs.build() : null;
    }

    /** The mesh the last built buffer became; its runs count only if they cover every vertex. */
    public static void meshed(Mesh mesh) {
        Baking baking = BAKING.get();
        Runs runs = baking.built;
        baking.built = null;
        if (runs != null && runs.vertexCount() == mesh.vertexCount()) MESHES.put(mesh, runs);
    }

    /** The blocks {@code mesh}'s vertices came from; null for a mesh baked without them. */
    @Nullable
    static Runs of(Mesh mesh) {
        return MESHES.get(mesh);
    }

    private static final class Baking {
        /** By identity, as buffers do not override equality; one a failed bake left behind goes with it. */
        final Map<Object, RunsBuilder> writing = new WeakHashMap<>();
        int block = NONE;
        Vector3f centre;
        Runs built;
    }

    private static final class RunsBuilder {
        private final List<Integer> ends = new ArrayList<>();
        private final List<Integer> blocks = new ArrayList<>();
        private final List<Vector3f> centres = new ArrayList<>();
        private int vertices;
        private boolean anyBlock;

        void add(int block, @Nullable Vector3f centre, int count) {
            vertices += count;
            int last = blocks.size() - 1;
            if (last >= 0 && blocks.get(last) == block && centres.get(last) == centre) {
                ends.set(last, vertices);
                return;
            }
            ends.add(vertices);
            blocks.add(block);
            centres.add(centre);
            anyBlock |= block != NONE;
        }

        boolean anyBlock() {
            return anyBlock;
        }

        Runs build() {
            float[] packed = new float[centres.size() * 3];
            for (int run = 0; run < centres.size(); run++) {
                Vector3f centre = centres.get(run);
                if (centre == null) continue;
                packed[run * 3] = centre.x;
                packed[run * 3 + 1] = centre.y;
                packed[run * 3 + 2] = centre.z;
            }
            return new Runs(ends.stream().mapToInt(Integer::intValue).toArray(),
                    blocks.stream().mapToInt(Integer::intValue).toArray(), packed);
        }
    }
}
