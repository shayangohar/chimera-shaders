// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import net.chimera.render.ChimeraTextures;
import net.chimera.render.ComputeKernel;
import net.chimera.render.GrownBuffer;
import net.chimera.render.PackAtlasMipmaps;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import net.vulkanmod.render.texture.SpriteUtil;
import net.vulkanmod.vulkan.Synchronization;
import net.vulkanmod.vulkan.Vulkan;
import net.vulkanmod.vulkan.device.DeviceManager;
import net.vulkanmod.vulkan.memory.StagingBuffer;
import net.vulkanmod.vulkan.memory.UniformBuffer;
import net.vulkanmod.vulkan.queue.CommandPool;
import net.vulkanmod.vulkan.queue.GraphicsQueue;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkMemoryHeap;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.LongStream;

import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_MEMORY_HEAP_DEVICE_LOCAL_BIT;
import static org.lwjgl.vulkan.VK10.vkCmdCopyBuffer;
import static org.lwjgl.vulkan.VK10.vkCmdDispatch;

/**
 * An atlas's vanilla animations, run from a copy of their frames on the GPU. VulkanMod blends and uploads every
 * animated sprite on the CPU each tick, which holds up a big modpack's frames. Here a tick moves counters. The last
 * one before a frame records one batch, where VulkanMod records its uploads, that writes the sprites that changed.
 * Those that a mod animates itself or that don't fit in the memory allowed keep their own tickers, as does an atlas
 * that {@link AtlasStorage} leaves as it was. Render thread only.
 */
public final class AtlasAnimations {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    private static final long LEAST_BUDGET = 64L << 20;
    /** An integrated GPU takes it from the player's own memory. */
    private static final long MOST_BUDGET = 256L << 20;
    /** More than the rounding bits of every time up to {@link SpriteShader#MOST_TICKS} take. */
    private static final long ROUNDING = 16L << 20;

    /** The memory every atlas's animations take. */
    private static long held;
    /** The atlases said to stay on the CPU, each with its reason. */
    private static final Set<String> REPORTED = new HashSet<>();

    /** The atlas's list this was built from, which every stitch replaces; null when nothing is built. */
    private List<TextureAtlasSprite.Ticker> tickers;
    /** Those of them left to tick themselves. */
    private List<TextureAtlasSprite.Ticker> rest = List.of();
    private VulkanImage image;
    private Resources resources;
    /** Whether the atlas's loop has asked for its tickers. */
    private boolean asked;

    /** What one build owns; its buffers and pipeline outlive it until no frame uses them. */
    private static final class Resources {
        final SpriteLayout layout;
        final SpriteClock clock;
        final long bytes;
        SpriteBatch batch;
        UniformBuffer buffer;
        /** The buffer's first contents on their way there; null once recorded, or when written in place. */
        UniformBuffer filling;
        ComputeKernel kernel;

        Resources(SpriteLayout layout) {
            this.layout = layout;
            this.clock = new SpriteClock(layout);
            this.bytes = layout.bytes();
            held += bytes;
        }

        /** False, with nothing to show for it, where the shader can't be built. */
        boolean create(VulkanImage atlas) {
            kernel = kernel(atlas);
            if (kernel == null) return false;
            batch = new SpriteBatch(layout);
            int size = Math.toIntExact(bytes);
            buffer = GrownBuffer.fixed(size, true);
            UniformBuffer written = buffer;
            if (!GrownBuffer.direct()) {
                filling = GrownBuffer.fixed(layout.jobs * Integer.BYTES, false);
                written = filling;
            }
            layout.fill(written.getPointer());
            kernel.writeBufferForAll(0, buffer.getId(), size);
            return true;
        }

        private static ComputeKernel kernel(VulkanImage atlas) {
            int[] bindings = new int[1 + atlas.mipLevels];
            Arrays.fill(bindings, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE);
            bindings[0] = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
            ComputeKernel made = ComputeKernel.create("animated textures", SpriteShader.source(atlas.mipLevels),
                    bindings, 0);
            for (int level = 0; made != null && level < atlas.mipLevels; level++) {
                made.writeImageForAll(1 + level, atlas.getLevelImageView(level), 0L, VK_IMAGE_LAYOUT_GENERAL);
            }
            return made;
        }

        void free() {
            held -= bytes;
            if (batch != null) batch.close();
            if (buffer != null) buffer.freeBuffer();
            if (filling != null) filling.freeBuffer();
            if (kernel != null) kernel.close();
        }
    }

    /**
     * Ticks the sprites the GPU animates, and records what they show where VulkanMod uploads: on the last tick
     * before a frame. Returns the atlas's other tickers, for the game to run.
     */
    public List<TextureAtlasSprite.Ticker> tick(TextureAtlas atlas, List<TextureAtlasSprite.Ticker> all) {
        asked = true;
        if (all.isEmpty()) return all;
        try {
            boolean uploads = SpriteUtil.shouldUpload();
            VulkanImage now = uploads ? ChimeraTextures.image(atlas) : image;
            if (all != tickers || now != image) {
                release();
                // the game's tickers keep the counters until a tick may upload, and while the sprites' levels are
                // about to change, or all of them would be copied again
                if (!uploads || now == null || PackAtlasMipmaps.swapDue(atlas)) return all;
                build(atlas, all, now);
            }
            if (resources == null) return rest;
            resources.clock.tick();
            if (uploads && resources.batch.collect(resources.clock)) record();
            return rest;
        } catch (RuntimeException | ReflectiveOperationException | OutOfMemoryError failure) {
            // the game's tickers go on from the counters
            LOGGER.warn("[chimera] animated textures: {} back on the CPU", atlas.location(), failure);
            release();
            // not tried again before the next stitch
            tickers = all;
            image = ChimeraTextures.image(atlas);
            rest = all;
            return all;
        }
    }

    private void build(TextureAtlas atlas, List<TextureAtlasSprite.Ticker> all, VulkanImage target)
            throws ReflectiveOperationException {
        tickers = all;
        image = target;
        rest = all;
        ResourceLocation location = atlas.location();
        String refusal = VanillaTickers.refusal(location);
        if (refusal != null) {
            if (!VanillaTickers.partial(location)) report(location, refusal);
            return;
        }
        List<AnimatedSprite> readable = new ArrayList<>();
        for (TextureAtlasSprite.Ticker ticker : all) {
            AnimatedSprite sprite = VanillaTickers.get().read(ticker, target.mipLevels);
            if (sprite != null) readable.add(sprite);
        }
        if (readable.isEmpty()) return;
        if (!AtlasStorage.writable(target)) {
            report(location, AtlasStorage.refusal(target));
            return;
        }
        List<AnimatedSprite> taken = fitting(readable, budget() - held);
        if (taken.isEmpty()) {
            report(location, "no memory is left for them");
            return;
        }
        resources = new Resources(new SpriteLayout(taken));
        if (!resources.create(target)) {
            resources.free();
            resources = null;
            report(location, "their shader can't be built");
            return;
        }
        Set<TextureAtlasSprite.Ticker> ours = Collections.newSetFromMap(new IdentityHashMap<>());
        taken.forEach(sprite -> ours.add(sprite.source()));
        rest = all.stream().filter(ticker -> !ours.contains(ticker)).toList();
        LOGGER.debug("[chimera] animated textures: {} of {} in {} on the GPU, {} MB", taken.size(), all.size(),
                location, resources.bytes >> 20);
    }

    private static void report(ResourceLocation atlas, String reason) {
        if (REPORTED.add(atlas + reason)) {
            LOGGER.info("[chimera] animated textures of {} stay on the CPU: {}", atlas, reason);
        }
    }

    /** Called when a tick of the atlas is over: another mod's loop never asks for the tickers. */
    public void afterLoop(TextureAtlas atlas, boolean animated) {
        if (animated && !asked) report(atlas.location(), "another mod runs their loop");
        asked = false;
    }

    /** How many of the atlas's sprites the GPU animates. */
    int count() {
        return resources == null ? 0 : resources.layout.sprites();
    }

    /** The sprites whose memory adds up to {@code budget} bytes at most, smallest first, in the order given. */
    static List<AnimatedSprite> fitting(List<AnimatedSprite> sprites, long budget) {
        long[] bytes = sprites.stream().mapToLong(AnimatedSprite::bytes).toArray();
        if (LongStream.of(bytes).sum() <= budget) return sprites;
        boolean[] taken = new boolean[bytes.length];
        long total = 0;
        var bySize = IntStream.range(0, bytes.length).boxed().sorted(Comparator.comparingLong(i -> bytes[i])).toList();
        for (int i : bySize) {
            total += bytes[i];
            if (total > budget) break;
            taken[i] = true;
        }
        return IntStream.range(0, bytes.length).filter(i -> taken[i]).mapToObj(sprites::get).toList();
    }

    private static long budget() {
        VkPhysicalDeviceMemoryProperties memory = DeviceManager.memoryProperties;
        long largest = 0;
        for (int i = 0; i < memory.memoryHeapCount(); i++) {
            VkMemoryHeap heap = memory.memoryHeaps(i);
            if ((heap.flags() & VK_MEMORY_HEAP_DEVICE_LOCAL_BIT) != 0) largest = Math.max(largest, heap.size());
        }
        return budget(largest, Integer.toUnsignedLong(DeviceManager.deviceProperties.limits().maxStorageBufferRange()));
    }

    /** A sixteenth of the device's memory within bounds, in a buffer no larger than a shader can address. */
    static long budget(long deviceMemory, long storageRange) {
        return Math.min(Math.clamp(deviceMemory / 16, LEAST_BUDGET, MOST_BUDGET), storageRange - ROUNDING);
    }

    /** Records the batch as VulkanMod records an upload: into the tick's open recording, or one of its own. */
    private void record() {
        Resources used = resources;
        ByteBuffer jobs = used.batch.jobs();
        // VulkanMod's staging memory: each frame's stays until its fence signals
        StagingBuffer staging = Vulkan.getStagingBuffer();
        staging.align(Integer.BYTES);
        staging.copyBuffer(jobs.remaining(), jobs);
        GraphicsQueue queue = DeviceManager.getGraphicsQueue();
        CommandPool.CommandBuffer recording = queue.getCommandBuffer();
        VkCommandBuffer commands = recording.getHandle();
        if (used.filling != null) fill(commands, used);
        used.batch.record(commands, used.buffer.getId(), staging.getId(), staging.getOffset(), image.getId(),
                image.getCurrentLayout(),
                (target, groupsX, groupsY) -> dispatch(target, used.kernel, groupsX, groupsY));
        image.setCurrentLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        if (queue.endIfNeeded(recording) != 0L) Synchronization.INSTANCE.addCommandBuffer(recording);
    }

    /** The batch's barriers make the copy visible to it. */
    private static void fill(VkCommandBuffer commands, Resources used) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            vkCmdCopyBuffer(commands, used.filling.getId(), used.buffer.getId(),
                    VkBufferCopy.calloc(1, stack).size((long) used.layout.jobs * Integer.BYTES));
        }
        used.filling.freeBuffer();
        used.filling = null;
    }

    private static void dispatch(VkCommandBuffer commands, ComputeKernel kernel, int groupsX, int groupsY) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            kernel.bind(commands, stack, kernel.currentFrame(), values -> {});
            vkCmdDispatch(commands, groupsX, groupsY, 1);
        }
    }

    /** Gives the counters back to the game's tickers and frees the frames once no recorded batch reads them. */
    public void release() {
        Resources old = resources;
        resources = null;
        tickers = null;
        image = null;
        rest = List.of();
        if (old == null) return;
        try {
            for (int i = 0; i < old.layout.sprites(); i++) {
                VanillaTickers.get().handBack(old.layout.sprite(i), old.clock.entry(i), old.clock.elapsed(i));
            }
        } catch (ReflectiveOperationException failure) {
            LOGGER.warn("[chimera] animated textures: counters lost", failure);
        } finally {
            old.free();
        }
    }
}
