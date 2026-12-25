// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.ChimeraMod;
import net.vulkanmod.render.PipelineManager;
import net.vulkanmod.render.chunk.WorldRenderer;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.Synchronization;
import net.vulkanmod.vulkan.Vulkan;
import net.vulkanmod.vulkan.device.DeviceManager;
import net.vulkanmod.vulkan.framebuffer.SwapChain;
import net.vulkanmod.vulkan.queue.Queue;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkQueryPoolCreateInfo;
import org.lwjgl.vulkan.VkQueueFamilyProperties;

import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.Arrays;
import java.util.List;

import static org.lwjgl.vulkan.VK10.VK_NOT_READY;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT;
import static org.lwjgl.vulkan.VK10.VK_QUERY_RESULT_64_BIT;
import static org.lwjgl.vulkan.VK10.VK_QUERY_TYPE_TIMESTAMP;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;
import static org.lwjgl.vulkan.VK10.vkCmdResetQueryPool;
import static org.lwjgl.vulkan.VK10.vkCmdWriteTimestamp;
import static org.lwjgl.vulkan.VK10.vkCreateQueryPool;
import static org.lwjgl.vulkan.VK10.vkDestroyQueryPool;
import static org.lwjgl.vulkan.VK10.vkGetPhysicalDeviceQueueFamilyProperties;
import static org.lwjgl.vulkan.VK10.vkGetQueryPoolResults;

/**
 * Debug GPU timer, on with {@code -Dchimera.gpuTimer}: timestamps around Chimera's passes in the main command
 * buffer, read back when the frame's slot comes round again, and logged per pass to debug.log every 5 s.
 */
public final class GpuTimer {
    public static final boolean ENABLED = ChimeraRenderer.debugFlag("chimera.gpuTimer");
    private static final int QUERIES = 1024;
    private static final long REPORT_NANOS = 5_000_000_000L;
    // a longer pause, such as a pack load, starts a new window
    private static final long GAP_NANOS = 1_000_000_000L;

    /** One frame slot's query pool and the pass open after each of its timestamps. */
    private static final class Slot {
        final long pool;
        final String[] paths = new String[QUERIES];
        final boolean[] opens = new boolean[QUERIES];
        final int[] draws = new int[QUERIES];
        int count;
        boolean complete;

        Slot(long pool) {
            this.pool = pool;
        }
    }

    private static final GpuTimings TIMINGS = new GpuTimings();
    private static final FramePacing PACING = new FramePacing();
    private static final ChunkReloadTimer RELOAD = new ChunkReloadTimer();
    private static final StackWalker STACK = StackWalker.getInstance();
    private static final GpuPassStack OPEN = new GpuPassStack();
    private static final long[] TICKS = new long[QUERIES];
    private static Slot[] slots = new Slot[0];
    private static boolean started;
    private static boolean stopped;
    private static boolean capLogged;
    private static double nanosPerTick;
    private static long tickMask;
    private static VkCommandBuffer frameCommands;
    private static Slot frameSlot;
    private static long windowStart;
    private static long lastBegin;
    private static int frameStarts;
    private static Object windowPlan;
    private static int windowWidth;
    private static int windowHeight;
    private static String heading;

    private GpuTimer() {}

    /**
     * Reads back the slot's last frame and opens this one, outside any rendering. A new {@code packPlan}, as on
     * every pack load, starts a new report.
     */
    static void beginFrame(VkCommandBuffer commands, Object packPlan) {
        if (!ENABLED || stopped) return;
        try {
            if (!started && !start()) return;
            long now = System.nanoTime();
            SwapChain swapChain = Vulkan.getSwapChain();
            if (lastBegin == 0 || now - lastBegin > GAP_NANOS || packPlan != windowPlan
                    || swapChain.getWidth() != windowWidth || swapChain.getHeight() != windowHeight) {
                startWindow(now, packPlan, swapChain);
                discardFrames();
            } else {
                frameStarts++;
                PACING.addInterval(now - lastBegin);
            }
            lastBegin = now;
            Slot slot = slot(Renderer.getCurrentFrame());
            if (slot.complete) read(slot);
            vkCmdResetQueryPool(commands, slot.pool, 0, QUERIES);
            slot.count = 0;
            slot.complete = false;
            OPEN.reset();
            frameCommands = commands;
            frameSlot = slot;
            write(GpuPassStack.ROOT, true);
            if (now - windowStart >= REPORT_NANOS && TIMINGS.frames() > 0) {
                ChimeraMainPass pass = ChimeraRenderer.getMainPass();
                ChimeraMod.LOGGER.debug(TIMINGS.report(heading, (now - windowStart) / 1e9, frameStarts)
                        + TerrainCpu.report(frameStarts) + (pass == null ? "" : pass.terrainReport())
                        + HostTerrain.report() + HiddenTerrain.report() + PACING.report());
                startWindow(now, packPlan, swapChain);
            }
        } catch (RuntimeException failure) {
            stop(failure);
        }
    }

    /** Times a frame the host's own main pass draws, as with shaders off. */
    public static void beginHostFrame(VkCommandBuffer commands) {
        if (ENABLED && !(Renderer.getInstance().getMainPass() instanceof ChimeraMainPass)) beginFrame(commands, null);
    }

    /** Ends a frame {@link #beginHostFrame} began; Chimera's own pass has ended its frames by then. */
    public static void endHostFrame(VkCommandBuffer commands) {
        if (ENABLED && !(Renderer.getInstance().getMainPass() instanceof ChimeraMainPass)) endFrame(commands);
    }

    /** One frame's render-thread waits from VulkanMod's frame diagnostics, just before they clear. */
    public static void frameWaits(long upload, long frame, long present) {
        if (started && !stopped) PACING.addWaits(upload, frame, present);
    }

    /** One frame's chunk sections from the same diagnostics: built by the workers, uploaded, and still waiting. */
    public static void chunkWork(int built, int uploaded, long bytes, int waiting) {
        if (!started || stopped) return;
        PACING.addChunks(built, uploaded, bytes);
        WorldRenderer terrain = WorldRenderer.getInstance();
        String reload = RELOAD.frame(System.nanoTime(), terrain.getSectionGrid(), built, uploaded, bytes, waiting);
        if (reload != null) {
            ChimeraMod.LOGGER.debug("[chimera] chunk reload: {}, {} builders, fast loading {}", reload,
                    terrain.getTaskDispatcher().getResourcesArray().length, ChunkLoading.fast() ? "on" : "off");
        }
    }

    /**
     * Names the code that handed VulkanMod's Synchronization a fence to wait on before the next submit, and the
     * first caller outside VulkanMod and Blaze3D.
     */
    public static void fenceAdded() {
        if (!started || stopped) return;
        List<StackWalker.StackFrame> frames = STACK.walk(stream -> stream
                .filter(frame -> !frame.getClassName().startsWith(GpuTimer.class.getName())
                        && !frame.getClassName().equals(Synchronization.class.getName()))
                .limit(16)
                .toList());
        if (frames.isEmpty()) return;
        String origin = null;
        for (int i = 1; i < frames.size() && origin == null; i++) {
            String owner = frames.get(i).getClassName();
            if (!owner.startsWith("net.vulkanmod.") && !owner.startsWith("com.mojang.blaze3d.")) {
                origin = frameName(frames.get(i));
            }
        }
        PACING.addFenceSource(frameName(frames.getFirst()) + (origin == null ? "" : " from " + origin));
    }

    private static String frameName(StackWalker.StackFrame frame) {
        String owner = frame.getClassName();
        return owner.substring(owner.lastIndexOf('.') + 1) + "." + frame.getMethodName();
    }

    public static void push(String name) {
        if (frameCommands == null || Renderer.getCommandBuffer() != frameCommands) return;
        write(OPEN.push(name), true);
    }

    public static void push(String prefix, String name) {
        if (frameCommands != null) push(prefix + " " + name);
    }

    /** Adds {@code count} indexed draws to the pass open now, counting each command of an indirect batch. */
    public static void terrainDraws(int count) {
        if (frameCommands == null || Renderer.getCommandBuffer() != frameCommands) return;
        frameSlot.draws[frameSlot.count - 1] += count;
    }

    /** Closes the innermost pass named {@code name} and any inside it. */
    public static void pop(String name) {
        if (frameCommands == null || Renderer.getCommandBuffer() != frameCommands) return;
        if (OPEN.pop(name)) write(OPEN.current(), false);
    }

    public static void pop(String prefix, String name) {
        if (frameCommands != null) pop(prefix + " " + name);
    }

    /** Writes the frame's last timestamp, just before its command buffer ends. */
    static void endFrame(VkCommandBuffer commands) {
        if (frameCommands == null || frameCommands != commands) return;
        try {
            // write keeps this last query free
            Slot slot = frameSlot;
            vkCmdWriteTimestamp(commands, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, slot.pool, slot.count);
            slot.paths[slot.count] = OPEN.current();
            slot.opens[slot.count] = false;
            slot.count++;
            slot.complete = true;
        } catch (RuntimeException failure) {
            stop(failure);
        } finally {
            frameCommands = null;
            frameSlot = null;
        }
    }

    /**
     * Drops unread frames: VulkanMod never submits a frame recorded during a swapchain update, so its slot keeps
     * an earlier frame's ticks.
     */
    static void discardFrames() {
        for (Slot slot : slots) {
            if (slot != null) slot.complete = false;
        }
    }

    /** Destroys the query pools; the device must be idle. */
    static void destroy() {
        for (Slot slot : slots) {
            if (slot == null) continue;
            vkDestroyQueryPool(Vulkan.getVkDevice(), slot.pool, null);
        }
        slots = new Slot[0];
        windowPlan = null;
        lastBegin = 0;
        started = false;
        frameCommands = null;
        frameSlot = null;
    }

    /** How many bits of the graphics queue's timestamps are valid; 0 when it writes none. */
    static int timestampBits() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer count = stack.mallocInt(1);
            vkGetPhysicalDeviceQueueFamilyProperties(DeviceManager.physicalDevice, count, null);
            VkQueueFamilyProperties.Buffer families = VkQueueFamilyProperties.malloc(count.get(0), stack);
            vkGetPhysicalDeviceQueueFamilyProperties(DeviceManager.physicalDevice, count, families);
            int family = Queue.getQueueFamilies().graphicsFamily;
            return family >= 0 && family < families.capacity() ? families.get(family).timestampValidBits() : 0;
        }
    }

    private static boolean start() {
        started = true;
        int validBits = timestampBits();
        if (validBits == 0) {
            stopped = true;
            ChimeraMod.LOGGER.warn("[chimera] GPU timer off: the graphics queue writes no timestamps");
            return false;
        }
        tickMask = validBits >= Long.SIZE ? -1L : (1L << validBits) - 1;
        nanosPerTick = DeviceManager.deviceProperties.limits().timestampPeriod();
        ChimeraMod.LOGGER.info("[chimera] GPU timer on: per-pass GPU times go to debug.log every {} s",
                REPORT_NANOS / 1_000_000_000L);
        return true;
    }

    private static void startWindow(long now, Object packPlan, SwapChain swapChain) {
        ChimeraRenderer.LoadedPack pack = ChimeraRenderer.loadedPack();
        windowStart = now;
        frameStarts = 0;
        windowPlan = packPlan;
        windowWidth = swapChain.getWidth();
        windowHeight = swapChain.getHeight();
        heading = DeviceManager.device.deviceName + ", driver " + DeviceManager.device.driverVersion + ", "
                + (pack == null || packPlan == null ? "no pack" : pack.path().getFileName()) + ", "
                + windowWidth + "x" + windowHeight
                + ", terrain " + PipelineManager.TERRAIN_VERTEX_FORMAT.getVertexSize() + " B";
        TIMINGS.reset();
        TerrainCpu.reset();
        PACING.reset();
    }

    private static Slot slot(int index) {
        if (index >= slots.length) slots = Arrays.copyOf(slots, index + 1);
        if (slots[index] == null) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkQueryPoolCreateInfo info = VkQueryPoolCreateInfo.calloc(stack).sType$Default()
                        .queryType(VK_QUERY_TYPE_TIMESTAMP).queryCount(QUERIES);
                LongBuffer pool = stack.mallocLong(1);
                int result = vkCreateQueryPool(Vulkan.getVkDevice(), info, null, pool);
                if (result != VK_SUCCESS) throw new IllegalStateException("vkCreateQueryPool returned " + result);
                slots[index] = new Slot(pool.get(0));
            }
        }
        return slots[index];
    }

    /** Adds the slot's last frame to the window, unless some of its timestamps never landed. */
    private static void read(Slot slot) {
        slot.complete = false;
        if (slot.count < 2) return;
        int result = vkGetQueryPoolResults(Vulkan.getVkDevice(), slot.pool, 0, slot.count, TICKS, Long.BYTES,
                VK_QUERY_RESULT_64_BIT);
        if (result == VK_NOT_READY) return;
        if (result != VK_SUCCESS) throw new IllegalStateException("vkGetQueryPoolResults returned " + result);
        TIMINGS.addFrame(TICKS, slot.paths, slot.opens, slot.draws, slot.count, nanosPerTick, tickMask);
    }

    private static void write(String path, boolean opens) {
        Slot slot = frameSlot;
        if (slot.count >= QUERIES - 1) {
            if (!capLogged) {
                capLogged = true;
                ChimeraMod.LOGGER.debug("[chimera] GPU timer: over {} timestamps in a frame; later passes count as "
                        + "the last one", QUERIES - 1);
            }
            return;
        }
        vkCmdWriteTimestamp(frameCommands, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, slot.pool, slot.count);
        slot.paths[slot.count] = path;
        slot.opens[slot.count] = opens;
        slot.draws[slot.count] = 0;
        slot.count++;
    }

    private static void stop(RuntimeException failure) {
        stopped = true;
        frameCommands = null;
        frameSlot = null;
        ChimeraMod.LOGGER.warn("[chimera] GPU timer stopped", failure);
    }
}
