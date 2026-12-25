// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.render.shader.ChimeraShaderLoader;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.memory.Buffer;
import net.vulkanmod.vulkan.memory.MemoryManager;
import net.vulkanmod.vulkan.memory.MemoryTypes;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkMemoryBarrier;

import java.nio.ByteBuffer;
import java.util.Arrays;

import static org.lwjgl.vulkan.VK10.*;

/**
 * Tests one view's sections against the depth its first draws left: a depth pyramid answers for each one's box in a
 * few reads. The waiting draws get their instance counts from the test, and the CPU reads its answers once the
 * frame's slot comes round again, so nothing waits.
 */
final class HiddenTest implements AutoCloseable {
    static final int LEVELS = 4;
    static final int TILE = 8;
    private static final int PYRAMID_VALUES = 4 * 4 * Integer.BYTES;
    static final int TEST_VALUES = PYRAMID_VALUES + 64 + 8 * Float.BYTES;
    private static final int GROUP = 64;
    private static final int COMMAND_BYTES = 5 * Integer.BYTES;
    /** How far a program may move a vertex from its place, in blocks. */
    static final float MARGIN = 0.25F;
    /** For a view's jitter and the raster's rounding. */
    private static final float SLACK_PIXELS = 2;
    /** Four steps of a depth near 1, where far terrain lies. */
    private static final float SLACK_DEPTH = 4 * 0x1p-24F;
    private static final int CACHED = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT
            | VK_MEMORY_PROPERTY_HOST_CACHED_BIT;

    /** What the tests of a report's frames found, in sections, and the quads of those nothing showed of. */
    static final class Counts {
        int frames;
        long hidden;
        long tested;
        long first;
        long recovered;
        long skipped;

        private void add(boolean early, boolean seen) {
            tested++;
            if (early) first++;
            else if (seen) recovered++;
            else skipped++;
        }
    }

    /** A storage buffer for the GPU alone, or one the CPU reads. */
    private static final class Storage extends Buffer {
        private final boolean read;

        Storage(int size, boolean read) {
            super(VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, read ? MemoryTypes.HOST_MEM : MemoryTypes.GPU_MEM);
            this.read = read;
            MemoryManager memory = MemoryManager.getInstance();
            if (read) {
                memory.createBuffer(this, size, usage, CACHED);
                data = memory.Map(allocation);
            } else {
                memory.createBuffer(this, size, usage, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
            }
        }

        int word(int index) {
            assert read;
            return MemoryUtil.memGetInt(data.get(0) + (long) index * Integer.BYTES);
        }
    }

    /** One frame slot's buffers, and the sections its last test covered. */
    private static final class Slot {
        final GrownBuffer sections = new GrownBuffer(false);
        final GrownBuffer commands = new GrownBuffer(false);
        Storage seen;
        HiddenSection[] tested = new HiddenSection[0];
        boolean[] first = new boolean[0];
        int[] quads = new int[0];
        int count;
    }

    private final ComputeKernel pyramid;
    private final ComputeKernel test;
    private final DepthSampleView depthView = new DepthSampleView();
    private final int[] base = new int[3];
    private Counts counts = new Counts();
    private Slot[] slots = new Slot[0];
    private Storage farthest;

    /** @throws IllegalStateException when a pass does not build */
    HiddenTest() {
        pyramid = kernel("pyramid", PYRAMID_VALUES, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                VK_DESCRIPTOR_TYPE_STORAGE_BUFFER);
        test = kernel("test", TEST_VALUES, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
                VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER);
    }

    private static ComputeKernel kernel(String name, int values, int... types) {
        ComputeKernel kernel = ComputeKernel.create("hidden terrain " + name, source(name), types, values);
        if (kernel == null) throw new IllegalStateException("the hidden terrain " + name + " did not build");
        return kernel;
    }

    static String source(String name) {
        return ChimeraShaderLoader.loadSource("hidden_terrain/" + name + ".comp");
    }

    /**
     * Notes in {@code history} what the slot's last frame saw, whose fence has passed. Returns how many quads belong to
     * sections nothing showed of, drawn or not, or -1 when that frame tested none.
     */
    int collect(HiddenHistory history) {
        Slot slot = slot();
        if (slot.count == 0) return -1;
        int hidden = 0;
        int frame = history.next();
        for (int i = 0; i < slot.count; i++) {
            boolean seen = slot.seen.word(i) != 0;
            if (seen) slot.tested[i].chimera$setLastSeen(frame);
            else hidden += slot.quads[i];
            slot.tested[i] = null;
            counts.add(slot.first[i], seen);
        }
        counts.frames++;
        counts.hidden += hidden;
        slot.count = 0;
        return hidden;
    }

    /** Hands the frame's lists to the GPU. */
    void upload(HiddenLists lists) {
        Slot slot = slot();
        int sections = lists.sections();
        if (slot.seen == null || slot.seen.getBufferSize() < sections * Integer.BYTES) {
            if (slot.seen != null) slot.seen.freeBuffer();
            slot.seen = new Storage(Math.max(1024, 2 * sections) * Integer.BYTES, true);
        }
        if (slot.tested.length < sections) {
            slot.tested = new HiddenSection[2 * sections];
            slot.first = new boolean[2 * sections];
            slot.quads = new int[2 * sections];
        }
        for (int i = 0; i < sections; i++) {
            slot.tested[i] = (HiddenSection) lists.owner(i);
            slot.first[i] = lists.first(i);
            slot.quads[i] = lists.quads(i);
        }
        int commands = 0;
        for (int list = 0; list < base.length; list++) {
            base[list] = commands;
            commands += lists.count(list);
        }
        slot.commands.ensure(Math.max(1L, commands) * COMMAND_BYTES);
        for (int list = 0; list < base.length; list++) {
            copy(lists.draws(list), slot.commands.address() + (long) base[list] * COMMAND_BYTES);
        }
        slot.sections.ensure(Math.max(1L, sections) * HiddenLists.SECTION_BYTES);
        writeSections(lists.records(), sections, base[HiddenLists.REST], base[HiddenLists.CUTOUT],
                slot.sections.address());
    }

    private static void copy(ByteBuffer from, long to) {
        MemoryUtil.memCopy(MemoryUtil.memAddress0(from), to, from.position());
    }

    /** The records with their draws counted from the start of the one command buffer. */
    static void writeSections(ByteBuffer records, int count, int rest, int cutout, long to) {
        for (int at = 0; at < count * HiddenLists.SECTION_BYTES; at += HiddenLists.SECTION_BYTES) {
            for (int box = 0; box < 24; box += Long.BYTES) {
                MemoryUtil.memPutLong(to + at + box, records.getLong(at + box));
            }
            MemoryUtil.memPutInt(to + at + 24, records.getInt(at + 24) + rest);
            MemoryUtil.memPutInt(to + at + 28, records.getInt(at + 28));
            MemoryUtil.memPutInt(to + at + 32, records.getInt(at + 32) + cutout);
            MemoryUtil.memPutInt(to + at + 36, records.getInt(at + 36));
        }
    }

    /** Draws {@code count} commands of {@code list} from its {@code start}. */
    void draw(VkCommandBuffer commands, int list, int start, int count) {
        if (count == 0) return;
        vkCmdDrawIndexedIndirect(commands, slot().commands.buffer().getId(),
                (long) (base[list] + start) * COMMAND_BYTES, count, COMMAND_BYTES);
    }

    /**
     * Tests the uploaded sections against {@code depth}, an attachment that only the view's first draws have
     * reached, and gives it back as one. {@code clip} takes positions from the camera to the clip space they were
     * drawn in, and {@code glRows} says that its rows run bottom-up. Outside any render pass.
     */
    void record(VkCommandBuffer commands, int sections, Matrix4fc clip, VulkanImage depth, boolean glRows) {
        Slot slot = slot();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int[] squares = squares(depth.width, depth.height);
            int last = LEVELS - 1;
            int bytes = (squares[2 * LEVELS + last] + squares[last] * squares[LEVELS + last]) * Float.BYTES;
            if (farthest == null || farthest.getBufferSize() < bytes) {
                if (farthest != null) farthest.freeBuffer();
                farthest = new Storage(bytes, false);
            }
            int depthTests = VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
            VulkanImage.transitionLayout(stack, commands, depth, depth.getCurrentLayout(),
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, depthTests, VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT,
                    VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
            GpuTimer.push("depth pyramid");
            ComputeKernel.FrameSlot frame = pyramid.currentFrame();
            pyramid.writeImage(frame, 0, depthView.ensure(depth), ChimeraSamplers.flat(false, true),
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            pyramid.writeBuffer(frame, 1, farthest.getId(), VK_WHOLE_SIZE);
            pyramid.bind(commands, stack, frame, values -> writePyramid(values, squares, depth.width, depth.height));
            vkCmdDispatch(commands, groups(depth.width, TILE * TILE), groups(depth.height, TILE * TILE), 1);
            barrier(stack, commands, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
            GpuTimer.pop("depth pyramid");
            GpuTimer.push("hidden test");
            frame = test.currentFrame();
            test.writeBuffer(frame, 0, slot.sections.buffer().getId(), VK_WHOLE_SIZE);
            test.writeBuffer(frame, 1, farthest.getId(), VK_WHOLE_SIZE);
            test.writeBuffer(frame, 2, slot.commands.buffer().getId(), VK_WHOLE_SIZE);
            test.writeBuffer(frame, 3, slot.seen.getId(), VK_WHOLE_SIZE);
            test.bind(commands, stack, frame,
                    values -> writeTest(values, squares, depth.width, depth.height, clip, glRows, sections));
            vkCmdDispatch(commands, groups(sections, GROUP), 1, 1);
            // and before the next frame's pyramid takes this one's place
            barrier(stack, commands, VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT | VK_PIPELINE_STAGE_HOST_BIT
                    | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_INDIRECT_COMMAND_READ_BIT
                    | VK_ACCESS_HOST_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT);
            GpuTimer.pop("hidden test");
            VulkanImage.transitionLayout(stack, commands, depth, depth.getCurrentLayout(),
                    VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0,
                    depthTests, VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT
                            | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);
        }
        slot.count = sections;
    }

    /** Every level's width in squares, then every height, then where each starts in the buffer. */
    static int[] squares(int width, int height) {
        int[] squares = new int[3 * LEVELS];
        int start = 0;
        for (int level = 0; level < LEVELS; level++) {
            int side = TILE << level;
            squares[level] = groups(width, side);
            squares[LEVELS + level] = groups(height, side);
            squares[2 * LEVELS + level] = start;
            start += squares[level] * squares[LEVELS + level];
        }
        return squares;
    }

    static void writePyramid(ByteBuffer values, int[] squares, int width, int height) {
        for (int i = 0; i < squares.length; i++) values.putInt(i * Integer.BYTES, squares[i]);
        values.putInt(3 * 16, width).putInt(3 * 16 + 4, height);
    }

    static void writeTest(ByteBuffer values, int[] squares, int width, int height, Matrix4fc clip, boolean glRows,
                          int sections) {
        writePyramid(values, squares, width, height);
        clip.get(PYRAMID_VALUES, values);
        int at = PYRAMID_VALUES + 64;
        values.putFloat(at, width / 2F).putFloat(at + 4, (glRows ? 1 : -1) * height / 2F);
        values.putFloat(at + 8, width / 2F).putFloat(at + 12, height / 2F);
        values.putInt(at + 16, sections).putFloat(at + 20, MARGIN);
        values.putFloat(at + 24, SLACK_PIXELS).putFloat(at + 28, SLACK_DEPTH);
    }

    private static int groups(int count, int size) {
        return (count + size - 1) / size;
    }

    private static void barrier(MemoryStack stack, VkCommandBuffer commands, int stages, int accesses) {
        vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, stages, 0, VkMemoryBarrier.calloc(1, stack)
                .sType$Default().srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT).dstAccessMask(accesses), null, null);
    }

    private Slot slot() {
        int index = Renderer.getCurrentFrame();
        if (index >= slots.length) slots = Arrays.copyOf(slots, index + 1);
        if (slots[index] == null) slots[index] = new Slot();
        return slots[index];
    }

    /** The counts since the last call. */
    Counts takeCounts() {
        Counts taken = counts;
        counts = new Counts();
        return taken;
    }

    /** Lets go of the sections tested in frames still under way, without reading what those find. */
    void release() {
        for (Slot slot : slots) {
            if (slot == null) continue;
            slot.count = 0;
            Arrays.fill(slot.tested, null);
        }
    }

    @Override
    public void close() {
        pyramid.close();
        test.close();
        depthView.destroy();
        for (Slot slot : slots) {
            if (slot == null) continue;
            slot.sections.free();
            slot.commands.free();
            if (slot.seen != null) slot.seen.freeBuffer();
        }
        if (farthest != null) farthest.freeBuffer();
        slots = new Slot[0];
        farthest = null;
    }
}
