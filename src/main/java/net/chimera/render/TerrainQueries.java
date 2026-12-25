// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.ChimeraMod;
import net.chimera.render.DepthFirst.Turn;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.Vulkan;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkQueryPoolCreateInfo;

import java.nio.LongBuffer;
import java.util.Arrays;

import static org.lwjgl.vulkan.VK10.*;

/**
 * What the GPU says of the opaque terrain a program drew: how long it took, and whether anything passed the checks of
 * {@link DepthFirst}. Results are read when the frame's slot comes round again.
 */
final class TerrainQueries {
    /** What drew the terrain, and is told of it frames later. */
    interface Program {
        /** A check of {@code draws} commands is back, with whether a pixel differed; null when no answer came. */
        void checked(Turn turn, int draws, Boolean differed);

        /** A frame's layers, all drawn in {@code way}, took {@code ticks} of the GPU's clock. */
        void timed(int way, long ticks);
    }

    /** A frame's layers; any more, such as those of a second view, go unmeasured. */
    private static final int LAYERS = 4;
    private static final int BEGUN = 2;

    private static final class Slot {
        final long times;
        final long nearer;
        final Turn[] checked = new Turn[LAYERS];
        final int[] draws = new int[LAYERS];
        Program program;
        int layers;
        int checks;
        boolean timed;
        /** How the layers were drawn; {@link #uncounted} when not all alike, or some another way. */
        int way;
        boolean uncounted;
        boolean complete;

        Slot(long times, long nearer) {
            this.times = times;
            this.nearer = nearer;
        }
    }

    private Slot[] slots = new Slot[0];
    private Slot open;
    private VkCommandBuffer commands;
    private boolean failed;

    /** Reads the slot's last frame, if it was measured, and gives {@code program} this one. Outside any rendering. */
    void beginFrame(VkCommandBuffer frame, Program program) {
        open = null;
        commands = frame;
        int index = Renderer.getCurrentFrame();
        if (index < slots.length && slots[index] != null && slots[index].complete) read(slots[index]);
        if (program == null || failed) return;
        try {
            open = slot(index);
        } catch (IllegalStateException failure) {
            failed = true;
            ChimeraMod.LOGGER.warn("[chimera] terrain can't be timed or checked, so it draws in one go", failure);
            return;
        }
        vkCmdResetQueryPool(frame, open.times, 0, LAYERS * BEGUN);
        vkCmdResetQueryPool(frame, open.nearer, 0, LAYERS);
        open.program = program;
        open.layers = 0;
        open.checks = 0;
        open.timed = false;
        open.uncounted = false;
        open.complete = true;
    }

    /** Whether what is drawn now is measured, and so can be checked. */
    boolean measures(Program program) {
        return open != null && open.program == program && open.layers < LAYERS
                && Renderer.getCommandBuffer() == commands;
    }

    void beginLayer() {
        vkCmdWriteTimestamp(commands, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, open.times, open.layers * BEGUN);
    }

    void endLayer(int way, boolean counted) {
        endTime();
        open.timed = false;
        open.uncounted |= !counted || open.layers > 0 && open.way != way;
        open.way = way;
        open.layers++;
    }

    /** Ends the layer's time here, before something it doesn't always do. */
    void endTime() {
        if (open.timed) return;
        open.timed = true;
        vkCmdWriteTimestamp(commands, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, open.times, open.layers * BEGUN + 1);
    }

    void beginCheck(Turn turn) {
        open.checked[open.checks] = turn;
        vkCmdBeginQuery(commands, open.nearer, open.checks, 0);
    }

    void endCheck(int draws) {
        open.draws[open.checks] = draws;
        vkCmdEndQuery(commands, open.nearer, open.checks++);
    }

    /** Drops unread frames, which VulkanMod may never have submitted. */
    void discardFrames() {
        for (Slot slot : slots) {
            if (slot != null) slot.complete = false;
        }
        open = null;
    }

    /** The device must be idle. */
    void destroy() {
        for (Slot slot : slots) {
            if (slot == null) continue;
            vkDestroyQueryPool(Vulkan.getVkDevice(), slot.times, null);
            vkDestroyQueryPool(Vulkan.getVkDevice(), slot.nearer, null);
        }
        slots = new Slot[0];
        open = null;
    }

    private void read(Slot slot) {
        slot.complete = false;
        Program program = slot.program;
        slot.program = null;
        if (slot.checks > 0) {
            long[] samples = new long[slot.checks];
            boolean answered = results(slot.nearer, samples);
            for (int i = 0; i < samples.length; i++) {
                program.checked(slot.checked[i], slot.draws[i], answered ? samples[i] != 0 : null);
            }
        }
        long[] ticks = new long[slot.layers * BEGUN];
        if (slot.layers == 0 || slot.uncounted || !results(slot.times, ticks)) return;
        long took = 0;
        for (int i = 0; i < ticks.length; i += BEGUN) took += ticks[i + 1] - ticks[i];
        // negative where the clock's valid bits have gone round
        if (took >= 0) program.timed(slot.way, took);
    }

    private static boolean results(long pool, long[] into) {
        return vkGetQueryPoolResults(Vulkan.getVkDevice(), pool, 0, into.length, into, Long.BYTES,
                VK_QUERY_RESULT_64_BIT) == VK_SUCCESS;
    }

    private Slot slot(int index) {
        if (index >= slots.length) slots = Arrays.copyOf(slots, index + 1);
        if (slots[index] == null) {
            if (GpuTimer.timestampBits() == 0) throw new IllegalStateException("the graphics queue has no clock");
            slots[index] = new Slot(pool(VK_QUERY_TYPE_TIMESTAMP, LAYERS * BEGUN),
                    pool(VK_QUERY_TYPE_OCCLUSION, LAYERS));
        }
        return slots[index];
    }

    private static long pool(int type, int queries) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer pool = stack.mallocLong(1);
            int result = vkCreateQueryPool(Vulkan.getVkDevice(), VkQueryPoolCreateInfo.calloc(stack).sType$Default()
                    .queryType(type).queryCount(queries), null, pool);
            if (result != VK_SUCCESS) throw new IllegalStateException("vkCreateQueryPool returned " + result);
            return pool.get(0);
        }
    }
}
