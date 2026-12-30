// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import com.mojang.blaze3d.platform.NativeImage;
import net.chimera.render.ComputeKernel;
import net.chimera.testing.HeadlessHost;
import net.chimera.testing.HeadlessVulkan;
import net.chimera.testing.HostBuffer;
import net.minecraft.world.inventory.InventoryMenu;
import net.vulkanmod.vulkan.device.DeviceManager;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageSubresourceRange;
import org.lwjgl.vulkan.VkQueryPoolCreateInfo;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.LongBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static net.chimera.testing.HeadlessVulkan.ok;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.lwjgl.vulkan.VK10.*;

/**
 * The animated textures of {@code -Pchimera.sprites.mods}: the same atlas from the game's tickers and from Chimera,
 * and what a tick of each costs.
 */
final class ModpackAnimationsTest {
    private static final String MODS = "chimera.sprites.mods";

    @Test
    void aModpacksAtlasIsTheSameForLess() throws Exception {
        assumeTrue(System.getProperty(MODS) != null, "no -P" + MODS);
        HeadlessVulkan.assumeEnabled();
        SpriteMixins mixins = new SpriteMixins();
        try (var host = (AutoCloseable) mixins.make(HeadlessHost.class, "Chimera modpack animations")) {
            mixins.run(Modpack.class, host);
        }
    }

    static final class Modpack implements Consumer<HeadlessHost> {
        private static final int SIZE = 8192;
        private static final int TICKS = 300;
        private static final int WARM_UP = 100;
        private final int[] elsewhere = new int[24 << 20];

        @Override
        public void accept(HeadlessHost host) {
            SpriteScene expected = new SpriteScene(SIZE, SpriteScene.LEVELS, false);
            SpriteScene scene = new SpriteScene(SIZE, SpriteScene.LEVELS, false);
            Map<String, byte[]> files = new HashMap<>();
            Path mods = Path.of(System.getProperty(MODS));
            try (var jars = Files.list(mods)) {
                for (Path jar : jars.filter(path -> path.toString().endsWith(".jar")).sorted().toList()) {
                    collect(new ZipInputStream(Files.newInputStream(jar)), files);
                }
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
            files.keySet().stream().filter(name -> name.endsWith(".mcmeta")).sorted()
                    .forEach(name -> add(files, name, expected, scene));
            files.clear();
            VulkanImage reference = StitchedAtlas.plain(expected);
            StitchedAtlas atlas = new StitchedAtlas(InventoryMenu.BLOCK_ATLAS);
            host.beginFrame();
            host.uploadTick(() -> atlas.atlas.upload(scene.stitched()));
            host.endFrame();
            for (VulkanImage image : new VulkanImage[] {reference, atlas.image()}) clear(host, image);
            host.beginFrame();
            host.uploadTick(() -> expected.stitch(reference));
            host.uploadTick(() -> scene.stitch(atlas.image()));
            host.endFrame();
            // the game has compiled shaders by then
            ComputeKernel.create("warm up", SpriteShader.source(SpriteScene.LEVELS), new int[] {
                VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
                VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE
            }, 0).close();
            try (Timer timer = new Timer(host)) {
                run(host, timer, () -> expected.tick(reference), atlas);
                System.out.printf(Locale.ROOT, "%d sprites, %d blended, %d on the GPU%n", scene.tickers.size(),
                        scene.read().stream().filter(AnimatedSprite::interpolated).count(),
                        atlas.animations.count());
            }
            for (int level = 0; level < SpriteScene.LEVELS; level++) compare(host, reference, atlas.image(), level);
            atlas.image().free();
            reference.free();
            atlas.atlas.clearTextureData();
            host.assertValid();
        }

        private void run(HeadlessHost host, Timer timer, Runnable game, StitchedAtlas atlas) {
            double[][] taken = new double[4][TICKS];
            for (int tick = 0; tick < TICKS; tick++) {
                host.beginFrame();
                forget();
                taken[0][tick] = timer.tick(0, game);
                forget();
                taken[1][tick] = timer.tick(1, atlas.atlas::cycleAnimationFrames);
                host.endFrame();
                vkQueueWaitIdle(host.gpu.queue());
                taken[2][tick] = timer.gpu(0);
                taken[3][tick] = timer.gpu(1);
            }
            System.out.printf(Locale.ROOT, "first tick: game %.1f ms, Chimera %.1f ms%n", taken[0][0], taken[1][0]);
            String[] names = {"game, CPU", "Chimera, CPU", "game, GPU", "Chimera, GPU"};
            for (int i = 0; i < names.length; i++) {
                double[] sorted = Arrays.copyOfRange(taken[i], WARM_UP, TICKS);
                Arrays.sort(sorted);
                System.out.printf(Locale.ROOT, "%s: median %.3f ms, 99th percentile %.3f ms%n", names[i],
                        sorted[sorted.length / 2], sorted[sorted.length * 99 / 100]);
            }
        }

        /** Other work between two ticks, which leaves nothing of the last in the processor's caches. */
        private void forget() {
            for (int i = 0; i < elsewhere.length; i += 16) elsewhere[i]++;
        }

        /** A mod's .mcmeta files for textures and the textures, from its jar and the jars in it. */
        private static void collect(ZipInputStream jar, Map<String, byte[]> files) throws IOException {
            for (ZipEntry entry = jar.getNextEntry(); entry != null; entry = jar.getNextEntry()) {
                String name = entry.getName();
                if (name.endsWith(".jar")) {
                    collect(new ZipInputStream(new ByteArrayInputStream(jar.readAllBytes())), files);
                } else if (name.startsWith("assets/") && name.contains("/textures/")
                        && (name.endsWith(".png.mcmeta") || name.endsWith(".png"))) {
                    files.putIfAbsent(name, jar.readAllBytes());
                }
            }
        }

        private static void add(Map<String, byte[]> files, String name, SpriteScene... scenes) {
            String metadata = new String(files.get(name), StandardCharsets.UTF_8);
            byte[] png = files.get(name.substring(0, name.length() - ".mcmeta".length()));
            if (png == null || !metadata.contains("\"animation\"")) return;
            try {
                BufferedImage image = ImageIO.read(new ByteArrayInputStream(png));
                for (SpriteScene scene : scenes) scene.add(image(image), metadata);
            } catch (IOException | RuntimeException failure) {
                System.out.println("left out " + name + ": " + failure);
            }
        }

        private static NativeImage image(BufferedImage from) {
            NativeImage image = new NativeImage(from.getWidth(), from.getHeight(), false);
            for (int y = 0; y < from.getHeight(); y++) {
                for (int x = 0; x < from.getWidth(); x++) {
                    int argb = from.getRGB(x, y);
                    image.setPixelRGBA(x, y, argb & 0xFF00FF00 | argb >> 16 & 0xFF | (argb & 0xFF) << 16);
                }
            }
            return image;
        }

        private static void clear(HeadlessHost host, VulkanImage image) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkCommandBuffer command = host.gpu.begin();
                image.transitionImageLayout(stack, command, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
                vkCmdClearColorImage(command, image.getId(), VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        VkClearColorValue.calloc(stack), VkImageSubresourceRange.calloc(stack)
                                .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(SpriteScene.LEVELS).layerCount(1));
                image.transitionImageLayout(stack, command, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                host.gpu.submitAndWait(stack);
            }
        }

        /** A strip at a time, for the memory two atlases of this size would take. */
        private static void compare(HeadlessHost host, VulkanImage wanted, VulkanImage found, int level) {
            int strip = Math.min(1024, SIZE >> level);
            long bytes = (long) (SIZE >> level) * strip * Integer.BYTES;
            try (HostBuffer first = new HostBuffer(host.gpu, bytes, VK_BUFFER_USAGE_TRANSFER_DST_BIT);
                 HostBuffer second = new HostBuffer(host.gpu, bytes, VK_BUFFER_USAGE_TRANSFER_DST_BIT)) {
                for (int y = 0; y < SIZE >> level; y += strip) {
                    host.read(wanted, level, y, strip, first);
                    host.read(found, level, y, strip, second);
                    assertEquals(-1, first.mapped.mismatch(second.mapped), "level " + level + ", strip at " + y);
                }
            }
        }
    }

    /** The CPU and GPU time of two recordings a frame. */
    static final class Timer implements AutoCloseable {
        private final HeadlessHost host;
        private final long queries;

        Timer(HeadlessHost host) {
            this.host = host;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                LongBuffer pool = stack.mallocLong(1);
                ok(vkCreateQueryPool(host.gpu.device(), VkQueryPoolCreateInfo.calloc(stack).sType$Default()
                        .queryType(VK_QUERY_TYPE_TIMESTAMP).queryCount(4), null, pool));
                queries = pool.get(0);
            }
        }

        double tick(int slot, Runnable tick) {
            long start = System.nanoTime();
            host.uploadTick(() -> {
                VkCommandBuffer commands = DeviceManager.getGraphicsQueue().getCommandBuffer().getHandle();
                vkCmdResetQueryPool(commands, queries, slot * 2, 2);
                vkCmdWriteTimestamp(commands, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, queries, slot * 2);
                tick.run();
                vkCmdWriteTimestamp(commands, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, queries, slot * 2 + 1);
            });
            return (System.nanoTime() - start) / 1e6;
        }

        /** Milliseconds, once the queue is idle. */
        double gpu(int slot) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                LongBuffer stamps = stack.mallocLong(2);
                ok(vkGetQueryPoolResults(host.gpu.device(), queries, slot * 2, 2, stamps, Long.BYTES,
                        VK_QUERY_RESULT_64_BIT));
                return (stamps.get(1) - stamps.get(0))
                        * (double) DeviceManager.deviceProperties.limits().timestampPeriod() / 1e6;
            }
        }

        @Override
        public void close() {
            vkDestroyQueryPool(host.gpu.device(), queries, null);
        }
    }
}
