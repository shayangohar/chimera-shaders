// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.render.shader.ChimeraShaderLoader;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.memory.Buffer;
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
 * few reads. The waiting draws get their instance counts from the test, and the CPU reads which sections it saw once
 * the frame's slot comes round again, so nothing waits.
 */
final class HiddenTest implements AutoCloseable {
    static final int LEVELS = 4;
    static final int TILE = 8;
    private static final int PYRAMID_VALUES = 4 * 4 * Integer.BYTES;
    static final int TEST_VALUES = PYRAMID_VALUES + 64 + 5 * 4 * Integer.BYTES;
    private static final int GROUP = 64;
    private static final int COMMAND_BYTES = 5 * Integer.BYTES;
    /** What was found starts with four counts, then lists the sections seen. */
    static final int FOUND_COUNTS = 4 * Integer.BYTES;
    /** How far beyond its blocks a section's box reaches for a program that moves none of them, in blocks. */
    static final float MARGIN = 0.25F;
    /** For a view's jitter and the raster's rounding. */
    static final float SLACK_PIXELS = 2;
    /** Sixteen steps of a depth near 1, where far terrain lies: more than rounding takes, five blocks at 512. */
    static final float SLACK_DEPTH = 16 * 0x1p-24F;

    /** What the tests since the last report found, in sections. */
    static final class Counts {
        int frames;
        long tested;
        long recovered;
        long skipped;
        /** The quads of sections nothing showed of, drawn or not. */
        long hidden;
    }

    /** A storage buffer for the GPU alone, or one the CPU reads, in cached memory where the device has some. */
    private static final class Storage extends Buffer {
        Storage(int size, boolean read) {
            super(VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT,
                    read ? MemoryTypes.HOST_MEM : MemoryTypes.GPU_MEM);
            createBuffer(size);
        }

        int word(int index) {
            return MemoryUtil.memGetInt(data.get(0) + (long) index * Integer.BYTES);
        }

        void clearCounts() {
            MemoryUtil.memSet(data.get(0), 0, FOUND_COUNTS);
        }
    }

    /** One frame slot's lists and buffers. */
    private static final class Slot {
        final HiddenLists lists = new HiddenLists();
        final GrownBuffer sections = new GrownBuffer(false);
        final GrownBuffer commands = new GrownBuffer(false);
        /** {@link HiddenLists#WHOLE}, which only the GPU writes. */
        Storage whole;
        Storage found;
        /** Whether the slot's last frame tested its lists. */
        boolean tested;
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
                VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
                VK_DESCRIPTOR_TYPE_STORAGE_BUFFER);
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
        if (!slot.tested) return -1;
        slot.tested = false;
        int sections = slot.lists.sections();
        int seen = Math.min(slot.found.word(0), sections);
        int frame = history.next();
        for (int i = 0; i < seen; i++) {
            ((HiddenSection) slot.lists.owner(slot.found.word(4 + i))).chimera$setLastSeen(frame);
        }
        slot.lists.release();
        int hidden = slot.found.word(3) / 6;
        counts.frames++;
        counts.tested += sections;
        counts.recovered += slot.found.word(1);
        counts.skipped += slot.found.word(2);
        counts.hidden += hidden;
        return hidden;
    }

    /** The frame's lists, empty, with room for {@code sections}. */
    HiddenLists lists(int sections) {
        Slot slot = slot();
        slot.sections.ensure((long) Math.max(1024, sections) * HiddenLists.SECTION_BYTES);
        int bytes = FOUND_COUNTS + Math.max(1024, sections) * Integer.BYTES;
        if (slot.found == null || slot.found.getBufferSize() < bytes) {
            if (slot.found != null) slot.found.freeBuffer();
            slot.found = null;
            slot.found = new Storage(bytes + bytes / 2, true);
        }
        slot.found.clearCounts();
        slot.lists.begin(slot.sections.address(), sections);
        return slot.lists;
    }

    /** Hands the filled lists to the GPU, with what testing them against a depth of this size takes. */
    void upload(int width, int height) {
        Slot slot = slot();
        int[] squares = squares(width, height);
        int last = LEVELS - 1;
        int bytes = (squares[2 * LEVELS + last] + squares[last] * squares[LEVELS + last]) * Float.BYTES;
        if (farthest == null || farthest.getBufferSize() < bytes) {
            if (farthest != null) farthest.freeBuffer();
            farthest = null;
            farthest = new Storage(bytes, false);
        }
        int commands = 0;
        for (int list = 0; list < base.length; list++) {
            base[list] = commands;
            commands += slot.lists.count(list);
        }
        int whole = Math.max(1024, slot.lists.count(HiddenLists.WHOLE)) * COMMAND_BYTES;
        if (slot.whole == null || slot.whole.getBufferSize() < whole) {
            if (slot.whole != null) slot.whole.freeBuffer();
            slot.whole = null;
            slot.whole = new Storage(whole + whole / 2, false);
        }
        slot.commands.ensure(Math.max(1L, commands) * COMMAND_BYTES);
        for (int list = 0; list < base.length; list++) {
            ByteBuffer draws = slot.lists.draws(list);
            MemoryUtil.memCopy(MemoryUtil.memAddress0(draws),
                    slot.commands.address() + (long) base[list] * COMMAND_BYTES, draws.position());
        }
    }

    /** Draws {@code count} commands of {@code list} from its {@code start}. */
    void draw(VkCommandBuffer commands, int list, int start, int count) {
        if (count == 0) return;
        Slot slot = slot();
        boolean whole = list == HiddenLists.WHOLE;
        vkCmdDrawIndexedIndirect(commands, whole ? slot.whole.getId() : slot.commands.buffer().getId(),
                (long) (whole ? start : base[list] + start) * COMMAND_BYTES, count, COMMAND_BYTES);
    }

    /**
     * How a view drew its first draws: {@code clip} takes positions round the eye to their clip space, and
     * {@code glRows} says that its rows run bottom-up. {@code margin} is how far vertices may be moved, and
     * {@code whole} whether {@link HiddenLists#WHOLE} is to be drawn too. Unless it {@code culls}, every draw stays.
     */
    record View(Matrix4fc clip, double eyeX, double eyeY, double eyeZ, boolean glRows, float margin, boolean whole,
                boolean culls) {}

    /**
     * Tests the uploaded sections against {@code depth}, of the size they were uploaded for and an attachment only the
     * view's first draws have reached, and gives it back as one. Outside any render pass.
     */
    void record(VkCommandBuffer commands, View view, VulkanImage depth) {
        Slot slot = slot();
        int sections = slot.lists.sections();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int[] squares = squares(depth.width, depth.height);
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
            test.writeBuffer(frame, 3, slot.found.getId(), VK_WHOLE_SIZE);
            test.writeBuffer(frame, 4, slot.whole.getId(), VK_WHOLE_SIZE);
            test.bind(commands, stack, frame, values -> {
                writePyramid(values, squares, depth.width, depth.height);
                writeView(values, view, depth.width, depth.height);
                writeLists(values, sections, base[HiddenLists.REST], base[HiddenLists.CUTOUT]);
            });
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
        slot.tested = true;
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

    static void writeView(ByteBuffer values, View view, int width, int height) {
        view.clip.get(PYRAMID_VALUES, values);
        int at = PYRAMID_VALUES + 64;
        values.putFloat(at, width / 2F).putFloat(at + 4, (view.glRows ? 1 : -1) * height / 2F);
        values.putFloat(at + 8, width / 2F).putFloat(at + 12, height / 2F);
        double x = Math.floor(view.eyeX);
        double y = Math.floor(view.eyeY);
        double z = Math.floor(view.eyeZ);
        values.putInt(at + 16, (int) x).putInt(at + 20, (int) y).putInt(at + 24, (int) z);
        values.putFloat(at + 32, (float) (view.eyeX - x)).putFloat(at + 36, (float) (view.eyeY - y));
        values.putFloat(at + 40, (float) (view.eyeZ - z)).putFloat(at + 44, view.margin);
        values.putFloat(at + 48, SLACK_PIXELS).putFloat(at + 52, SLACK_DEPTH);
        values.putInt(at + 64, view.whole ? 1 : 0).putInt(at + 68, view.culls ? 1 : 0);
    }

    /** How many sections there are, and where the two lists that wait for the test start in the commands. */
    static void writeLists(ByteBuffer values, int sections, int rest, int cutout) {
        int at = PYRAMID_VALUES + 64;
        values.putInt(at + 28, sections).putInt(at + 56, rest).putInt(at + 60, cutout);
    }

    private static int groups(int count, int size) {
        return (count + size - 1) / size;
    }

    /** After the compute passes, and after vertex stages that told the CPU something ({@link PlacedCheck}). */
    private static void barrier(MemoryStack stack, VkCommandBuffer commands, int stages, int accesses) {
        vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_VERTEX_SHADER_BIT,
                stages, 0, VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT)
                        .dstAccessMask(accesses), null, null);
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
            slot.tested = false;
            slot.lists.release();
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
            if (slot.found != null) slot.found.freeBuffer();
            if (slot.whole != null) slot.whole.freeBuffer();
        }
        if (farthest != null) farthest.freeBuffer();
        slots = new Slot[0];
        farthest = null;
    }
}
