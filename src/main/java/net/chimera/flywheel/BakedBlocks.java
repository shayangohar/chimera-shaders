// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import com.google.common.collect.MapMaker;
import dev.engine_room.flywheel.api.model.Mesh;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.Map;
import java.util.WeakHashMap;
import net.chimera.render.vertex.SeparateAoColor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.client.model.IQuadTransformer;
import net.vulkanmod.vulkan.util.ColorUtil;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The block and separateAo colour of each baked vertex. Flywheel's model baking reports the block it tessellates,
 * each quad it writes and the mesh each buffer becomes ({@code net.chimera.flywheel.mixin}). Flywheel bakes on
 * its worker threads, each bake on one of them.
 */
public final class BakedBlocks {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    private static final ThreadLocal<Baking> BAKING = ThreadLocal.withInitial(Baking::new);
    /** Whether runs that missed vertices were reported; once is enough. */
    private static volatile boolean missed;
    /** By identity, and gone with the mesh. */
    private static final Map<Mesh, Runs> MESHES = new MapMaker().weakKeys().makeMap();

    private BakedBlocks() {
    }

    /** A run's block when there was none, as for a partial model. */
    static final int NONE = -1;

    /**
     * Consecutive vertices from one block: the vertex each run ends before, its block as the game numbers block
     * states ({@link #NONE} for none) and the block's centre in the mesh, three floats a run. The tint with
     * brightness in alpha is per vertex, as the corners of one quad can differ.
     */
    record Runs(int[] ends, int[] blocks, float[] centres, int[] separateAo) {
    }

    /** A block's model is tessellated next, with {@code pose} placing the block; a partial model bakes with air. */
    public static void begin(BlockState block, Matrix4fc pose) {
        begin(block.isAir() ? NONE : Block.getId(block), pose);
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

    /** Keeps the tint even at zero brightness. The short putBulkData overload uses white corners at full light. */
    public static void wrote(Object buffer, int[] quad, @Nullable float[] brightness, float red, float green,
                             float blue, boolean readColour) {
        Baking baking = BAKING.get();
        RunsBuilder runs = baking.writing.computeIfAbsent(buffer, unused -> new RunsBuilder());
        int count = quad.length / IQuadTransformer.STRIDE;
        runs.add(baking.block, baking.centre, count);
        for (int i = 0; i < count; i++) {
            int colour = readColour ? quad[i * IQuadTransformer.STRIDE + IQuadTransformer.COLOR] : -1;
            float shade = brightness == null ? 1 : brightness[i];
            runs.separateAo.add(SeparateAoColor.rgba(red * ColorUtil.RGBA.unpackR(colour),
                    green * ColorUtil.RGBA.unpackG(colour), blue * ColorUtil.RGBA.unpackB(colour), shade));
            runs.shaded |= shade != 1;
        }
    }

    /**
     * {@code buffer} became {@code mesh}; its runs count if they name a block or carry shade. Runs that miss
     * vertices mean a hook did not apply, and are reported once.
     */
    public static void meshed(Object buffer, Mesh mesh) {
        RunsBuilder runs = BAKING.get().writing.remove(buffer);
        if (runs == null || (!runs.anyBlock && !runs.shaded)) return;
        if (runs.vertices == mesh.vertexCount()) {
            MESHES.put(mesh, runs.build());
        } else if (!missed) {
            missed = true;
            LOGGER.warn("[chimera] flywheel: a baked mesh has {} vertices but its quads {}; meshes like it carry no "
                    + "block ids or separate AO", mesh.vertexCount(), runs.vertices);
        }
    }

    /** The blocks and colours of {@code mesh}, or null if it carries neither block ids nor shade. */
    @Nullable
    static Runs of(Mesh mesh) {
        return MESHES.get(mesh);
    }

    private static final class Baking {
        /** By identity, as buffers do not override equality; one a failed bake left behind goes with it. */
        final Map<Object, RunsBuilder> writing = new WeakHashMap<>();
        int block = NONE;
        Vector3f centre;
    }

    private static final class RunsBuilder {
        private final IntArrayList ends = new IntArrayList();
        private final IntArrayList blocks = new IntArrayList();
        private final FloatArrayList centres = new FloatArrayList();
        private final IntArrayList separateAo = new IntArrayList();
        /** The last run's centre: one block's quads share it. */
        private Vector3f lastCentre;
        private int vertices;
        private boolean anyBlock;
        private boolean shaded;

        void add(int block, @Nullable Vector3f centre, int count) {
            vertices += count;
            int last = blocks.size() - 1;
            if (last >= 0 && blocks.getInt(last) == block && lastCentre == centre) {
                ends.set(last, vertices);
                return;
            }
            ends.add(vertices);
            blocks.add(block);
            centres.add(centre == null ? 0 : centre.x);
            centres.add(centre == null ? 0 : centre.y);
            centres.add(centre == null ? 0 : centre.z);
            lastCentre = centre;
            anyBlock |= block != NONE;
        }

        Runs build() {
            return new Runs(ends.toIntArray(), blocks.toIntArray(), centres.toFloatArray(), separateAo.toIntArray());
        }
    }
}
