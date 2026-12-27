// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import net.chimera.testing.HeadlessVulkan;
import net.chimera.testing.HostBuffer;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkMemoryRequirements;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static net.chimera.testing.HeadlessVulkan.ok;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.*;

/** What the store keeps reaches the GPU's memory, and nothing a frame may still draw is written over. */
final class LodPagesTest {
    private static final int FRAMES = 3;

    /** Pages without memory behind them, and frames that end when told. */
    static final class Pretend implements LodPages.Memory {
        final ArrayDeque<Runnable> later = new ArrayDeque<>();
        final List<LodPages.Page> destroyed = new ArrayList<>();
        final ByteBuffer staging = MemoryUtil.memCalloc(LodPages.STAGING_BYTES);
        int room = Integer.MAX_VALUE;
        int made;
        int copied;
        int awaited;

        @Override
        public LodPages.Page page(int bytes, LodPages.Kind kind) {
            if (made == room) return null;
            made++;
            return new LodPages.Page(bytes, kind) {
                @Override
                long address() {
                    return 0;
                }

                @Override
                void destroy() {
                    destroyed.add(this);
                }
            };
        }

        @Override
        public long staging() {
            return MemoryUtil.memAddress(staging);
        }

        @Override
        public void copy(List<LodPages.Copy> copies) {
            copied += copies.size();
        }

        @Override
        public void awaitCopies() {
            awaited++;
        }

        @Override
        public void afterFrames(Runnable done) {
            later.add(done);
        }

        void finishFrames() {
            while (!later.isEmpty()) later.poll().run();
        }
    }

    private static ByteBuffer quads(int quads) {
        return ByteBuffer.allocateDirect(quads * LodPages.QUAD_BYTES);
    }

    @Test
    void aFreedRangeWaitsForItsFrames() {
        Pretend memory = new Pretend();
        LodPages pages = new LodPages(memory);
        LodPages.Range first = pages.store(quads(100), LodPages.Kind.SOLID);
        pages.free(first);
        assertNotEquals(first.start, pages.store(quads(100), LodPages.Kind.SOLID).start);
        memory.finishFrames();
        assertEquals(first.start, pages.store(quads(100), LodPages.Kind.SOLID).start);
    }

    @Test
    void waterHasPagesOfItsOwn() {
        Pretend memory = new Pretend();
        LodPages pages = new LodPages(memory);
        LodPages.Range solid = pages.store(quads(10), LodPages.Kind.SOLID);
        LodPages.Range water = pages.store(quads(10), LodPages.Kind.WATER);
        assertNotSame(solid.page, water.page);
        assertSame(water.page, pages.store(quads(10), LodPages.Kind.WATER).page);
        assertEquals(2, memory.made);
    }

    @Test
    void whatIsLargerThanAPageGetsOneItsSize() {
        Pretend memory = new Pretend();
        LodPages pages = new LodPages(memory);
        int most = LodPages.Kind.BOXES.pageBytes / LodPages.QUAD_BYTES;
        assertEquals(0, pages.store(quads(most + 1), LodPages.Kind.BOXES).start);
        LodPages.Range small = pages.store(quads(1), LodPages.Kind.BOXES);
        assertEquals(LodPages.Kind.BOXES, small.page.kind);
        assertEquals(2, memory.made);
    }

    @Test
    void anEmptyPageGoesUnlessItIsTheLast() {
        Pretend memory = new Pretend();
        LodPages pages = new LodPages(memory);
        int largest = 32768;
        List<LodPages.Range> ranges = new ArrayList<>();
        for (int i = 0; i <= LodPages.Kind.WATER.pageBytes / LodPages.QUAD_BYTES / largest; i++) {
            ranges.add(pages.store(quads(largest), LodPages.Kind.WATER));
        }
        assertEquals(2, memory.made);
        ranges.forEach(pages::free);
        assertTrue(memory.destroyed.isEmpty());
        memory.finishFrames();
        assertEquals(1, memory.destroyed.size());
        pages.trim();
        assertEquals(2, memory.destroyed.size());
    }

    @Test
    void withoutRoomNothingIsStored() {
        Pretend memory = new Pretend();
        memory.room = 0;
        assertNull(new LodPages(memory).store(quads(1), LodPages.Kind.SOLID));
    }

    @Test
    void aFullRingIsHandedOverAndAwaited() {
        Pretend memory = new Pretend();
        LodPages pages = new LodPages(memory);
        for (int i = 0; i < 16; i++) pages.store(quads(32768), LodPages.Kind.SOLID);
        assertEquals(0, memory.copied);
        LodPages.Range last = pages.store(quads(1), LodPages.Kind.SOLID);
        assertEquals(16, memory.copied);
        assertEquals(1, memory.awaited);
        // a copy into a range freed before it was handed over could land after the range's next one
        pages.free(last);
        pages.submit();
        assertEquals(16, memory.copied);
    }

    @Test
    void aReserveStaysFree() {
        long gigabyte = 1L << 30;
        assertTrue(MemoryBudget.fits(64 << 20, 16 * gigabyte, 15 * gigabyte, 14 * gigabyte));
        assertFalse(MemoryBudget.fits(64 << 20, 16 * gigabyte, 15 * gigabyte, 14 * gigabyte + (470L << 20)));
        // a quarter of a small heap
        assertTrue(MemoryBudget.fits(64 << 20, gigabyte / 2, gigabyte / 2, 200 << 20));
        assertFalse(MemoryBudget.fits(64 << 20, gigabyte / 2, gigabyte / 2, 400 << 20));
    }

    /** Pages on a real device, copied to by a command buffer of their own, as outside any frame. */
    private static final class Real implements LodPages.Memory, AutoCloseable {
        private final HeadlessVulkan.Device gpu;
        private final boolean mapped;
        private final HostBuffer staging;
        private final List<DevicePage> pages = new ArrayList<>();
        private final ArrayDeque<Map.Entry<Integer, Runnable>> later = new ArrayDeque<>();
        int frame;

        Real(HeadlessVulkan.Device gpu, boolean mapped) {
            this.gpu = gpu;
            this.mapped = mapped;
            staging = new HostBuffer(gpu, LodPages.STAGING_BYTES, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        }

        final class DevicePage extends LodPages.Page {
            final HostBuffer host;
            final long buffer;
            private long memory;

            DevicePage(int bytes, LodPages.Kind kind) {
                super(bytes, kind);
                int usage = VK_BUFFER_USAGE_TRANSFER_SRC_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT;
                host = mapped ? new HostBuffer(gpu, bytes, usage) : null;
                buffer = mapped ? host.buffer : plain(bytes, usage);
            }

            private long plain(int bytes, int usage) {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    LongBuffer handle = stack.mallocLong(1);
                    ok(vkCreateBuffer(gpu.device(), VkBufferCreateInfo.calloc(stack).sType$Default().size(bytes)
                            .usage(usage).sharingMode(VK_SHARING_MODE_EXCLUSIVE), null, handle));
                    long created = handle.get(0);
                    VkMemoryRequirements needs = VkMemoryRequirements.calloc(stack);
                    vkGetBufferMemoryRequirements(gpu.device(), created, needs);
                    memory = gpu.allocate(stack, needs, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
                    ok(vkBindBufferMemory(gpu.device(), created, memory, 0));
                    return created;
                }
            }

            @Override
            long address() {
                return mapped ? MemoryUtil.memAddress(host.mapped) : 0;
            }

            @Override
            void destroy() {
                pages.remove(this);
                if (mapped) {
                    host.close();
                    return;
                }
                vkDestroyBuffer(gpu.device(), buffer, null);
                vkFreeMemory(gpu.device(), memory, null);
            }
        }

        @Override
        public LodPages.Page page(int bytes, LodPages.Kind kind) {
            assertTrue(MemoryBudget.fits(gpu.physical(), false, bytes, true));
            DevicePage page = new DevicePage(bytes, kind);
            pages.add(page);
            return page;
        }

        @Override
        public long staging() {
            return MemoryUtil.memAddress(staging.mapped);
        }

        @Override
        public void copy(List<LodPages.Copy> copies) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkCommandBuffer command = gpu.begin();
                for (LodPages.Copy copy : copies) {
                    vkCmdCopyBuffer(command, staging.buffer, ((DevicePage) copy.range().page).buffer,
                            VkBufferCopy.calloc(1, stack).srcOffset(copy.from()).dstOffset(copy.target())
                                    .size(copy.bytes()));
                }
                gpu.submitAndWait(stack);
            }
        }

        @Override
        public void awaitCopies() {
        }

        @Override
        public void afterFrames(Runnable done) {
            later.add(Map.entry(frame + FRAMES, done));
        }

        void endFrame() {
            frame++;
            while (!later.isEmpty() && later.peek().getKey() <= frame) later.poll().getValue().run();
        }

        /** What the GPU finds in {@code range}. */
        byte[] read(LodPages.Range range) {
            int bytes = range.quads * LodPages.QUAD_BYTES;
            try (MemoryStack stack = MemoryStack.stackPush();
                    HostBuffer back = new HostBuffer(gpu, bytes, VK_BUFFER_USAGE_TRANSFER_DST_BIT)) {
                VkCommandBuffer command = gpu.begin();
                vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0,
                        VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                                .dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT), null, null);
                vkCmdCopyBuffer(command, ((DevicePage) range.page).buffer, back.buffer,
                        VkBufferCopy.calloc(1, stack).srcOffset((long) range.start * LodPages.QUAD_BYTES)
                                .size(bytes));
                HostBuffer.hostReads(stack, command);
                gpu.submitAndWait(stack);
                byte[] read = new byte[bytes];
                back.mapped.get(read);
                return read;
            }
        }

        @Override
        public void close() {
            for (DevicePage page : List.copyOf(pages)) page.destroy();
            staging.close();
        }
    }

    /** Sections come and go for some hundred frames; each still holds its own bytes at the end. */
    private static void comeAndGo(boolean mapped) {
        HeadlessVulkan.assumeEnabled();
        Random random = new Random(9);
        Map<LodPages.Range, byte[]> held = new HashMap<>();
        try (HeadlessVulkan.Device gpu = new HeadlessVulkan.Device("chimera-lod-pages", VK_QUEUE_TRANSFER_BIT);
                Real memory = new Real(gpu, mapped)) {
            LodPages pages = new LodPages(memory);
            Set<Integer> starts = new HashSet<>();
            int reused = 0;
            for (int frame = 0; frame < 300; frame++) {
                for (int upload = 0; upload < 6; upload++) {
                    byte[] bytes = new byte[(1 + random.nextInt(frame % 50 == 0 ? 32768 : 2000)) * 32];
                    random.nextBytes(bytes);
                    LodPages.Range range = pages.store(ByteBuffer.allocateDirect(bytes.length).put(bytes).flip(),
                            random.nextInt(4) == 0 ? LodPages.Kind.WATER : LodPages.Kind.SOLID);
                    assertNotNull(range);
                    if (range.page.kind == LodPages.Kind.SOLID && !starts.add(range.start)) reused++;
                    held.put(range, bytes);
                }
                for (LodPages.Range range : List.copyOf(held.keySet())) {
                    if (random.nextInt(20) != 0) continue;
                    held.remove(range);
                    pages.free(range);
                }
                pages.submit();
                memory.endFrame();
            }
            assertTrue(reused > 100, reused + " ranges used again");
            held.forEach((range, bytes) -> assertArrayEquals(bytes, memory.read(range)));
        }
    }

    @Test
    void stagedSectionsArriveWhole() {
        comeAndGo(false);
    }

    @Test
    void mappedSectionsArriveWhole() {
        comeAndGo(true);
    }
}
