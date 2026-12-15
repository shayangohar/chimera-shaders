// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.material.Material;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.lwjgl.system.MemoryUtil;

/**
 * One frame slot's copy of what an engine draws with. The renderer records frames ahead of the GPU, so the data
 * the GPU reads for one frame must not change under it: each slot keeps its own buffers and catches up when its
 * turn comes round.
 */
final class SlotData<B extends SlotData.Buffer> {
    final B uniforms;
    final B instances;
    final B embeddings;
    /** Each draw's values, {@link #DRAW_STEP} apart in the order the draws are listed. */
    final B draws;
    final B lightTable;
    final B lightData;
    /** The cull pass's work groups, each an instancer and its first instance (InstanceCulling). */
    final B cullJobs;
    /** Each drawing instancer's model sphere, span and lists, for the cull pass. */
    final B cullInstancers;
    /** How many instances each instancer's main and shadow lists hold; only the GPU writes them. */
    final B cullCounts;
    /** Each listed draw's indirect commands, main view's then shadow pass's. */
    final B drawCommands;
    /** The distance between two draws' values: a multiple of every device's uniform buffer offset alignment. */
    static final int DRAW_STEP = 256;
    /** Room after the listed draws' values for those of the breaking overlay's draws, at first. */
    static final int EXTRA_DRAWS = 32;
    /** What the cull buffers hold at least, as a frame that does not cull still binds nothing empty. */
    private static final long MIN_CULL_BYTES = 64;
    /** The frame this slot last copied instances in. */
    private long syncedAt;
    private long lightVersion = -1;
    /** The overlay draws the room after the listed draws holds; grows when the overlay wants more. */
    private int extraDraws = EXTRA_DRAWS;

    /** Memory the CPU writes for the GPU, grown by being replaced. */
    interface Buffer {
        /** Makes room for {@code bytes}; true when the memory was replaced and holds nothing. */
        boolean ensure(long bytes);

        long address();

        /** Notes {@code bytes} written at {@code offset}, for memory that copies them over to the GPU's. */
        default void wrote(long offset, long bytes) {
        }

        /** Copies {@code bytes} from {@code from} to {@code offset}. */
        default void put(long from, long offset, long bytes) {
            MemoryUtil.memCopy(from, address() + offset, bytes);
            wrote(offset, bytes);
        }

        /** Gives the memory back once the frames using it are done. */
        default void free() {
        }
    }

    SlotData(Supplier<B> buffers) {
        this.uniforms = buffers.get();
        this.instances = buffers.get();
        this.embeddings = buffers.get();
        this.draws = buffers.get();
        this.lightTable = buffers.get();
        this.lightData = buffers.get();
        this.cullJobs = buffers.get();
        this.cullInstancers = buffers.get();
        this.cullCounts = buffers.get();
        this.drawCommands = buffers.get();
    }

    List<B> buffers() {
        return List.of(uniforms, instances, embeddings, draws, lightTable, lightData, cullJobs, cullInstancers,
                cullCounts, drawCommands);
    }

    /** Brings the slot up to the frame just prepared. No buffer is left empty, as a descriptor needs a range. */
    void sync(UniformBlock block, Instancers instancers, Embeddings embeddingData, LightSections light) {
        sync(block, instancers, embeddingData, light, 0, draw -> false);
    }

    /**
     * As the sync above, with {@code listWords} uints after the instances for the cull pass's lists, and the
     * {@code listed} draws drawing through them.
     */
    void sync(UniformBlock block, Instancers instancers, Embeddings embeddingData, LightSections light,
              int listWords, Predicate<InstancedDraw> listed) {
        int bytes = instancers.motion() ? FlwUniform.MOTION_BYTES : FlwUniform.BYTES;
        uniforms.ensure(bytes);
        uniforms.put(block.address(), 0, bytes);
        syncInstances(instancers, listWords);
        for (B cull : List.of(cullJobs, cullInstancers, cullCounts, drawCommands)) cull.ensure(MIN_CULL_BYTES);
        embeddings.ensure(Math.max(Embeddings.MATRIX_BYTES, embeddingData.matrixBytes()));
        embeddings.put(embeddingData.matrices(), 0, embeddingData.matrixBytes());
        List<InstancedDraw> drawn = instancers.draws();
        draws.ensure((long) (drawn.size() + extraDraws) * DRAW_STEP);
        for (int i = 0; i < drawn.size(); i++) {
            writeDraw(i, drawn.get(i), drawn.get(i).material, listed.test(drawn.get(i)));
        }
        syncLight(light);
    }

    /** How many overlay draws fit after the listed ones. */
    int extraDraws() {
        return extraDraws;
    }

    /** Makes room for {@code wanted} overlay draws from the next {@link #sync} on; the buffer cannot grow mid-frame. */
    void wantExtraDraws(int wanted) {
        extraDraws = Math.max(extraDraws, wanted);
    }

    /** Writes the values of the draw at {@code index}: {@code draw}'s, in material {@code as}. */
    void writeDraw(int index, InstancedDraw draw, Material as, boolean listed) {
        draw.writeUniform(draws.address() + (long) index * DRAW_STEP, as, listed);
        draws.wrote((long) index * DRAW_STEP, DRAW_STEP);
    }

    private void syncLight(LightSections light) {
        int[] table = light.table();
        boolean replaced = lightTable.ensure((long) table.length * Integer.BYTES)
                | lightData.ensure(Math.max(Integer.BYTES, light.dataBytes()));
        if (!replaced && light.version() == lightVersion) return;
        for (int i = 0; i < table.length; i++) {
            MemoryUtil.memPutInt(lightTable.address() + (long) i * Integer.BYTES, table[i]);
        }
        lightTable.wrote(0, (long) table.length * Integer.BYTES);
        lightData.put(light.data(), 0, light.dataBytes());
        lightVersion = light.version();
    }

    private void syncInstances(Instancers instancers, int listWords) {
        long words = (long) instancers.instanceWords() + listWords;
        boolean all = instances.ensure(Math.max(Integer.BYTES, words * Integer.BYTES))
                || instancers.laidOutAt() > syncedAt;
        for (PackedInstancer<?> instancer : instancers.drawn()) {
            if (!all && instancer.packedAt() <= syncedAt) continue;
            instances.put(instancer.data(), (long) instancer.base * Integer.BYTES,
                    (long) instancer.packedCount() * instancer.stride);
            instancer.copyPrevious(instances);
        }
        syncedAt = instancers.frame();
    }
}
