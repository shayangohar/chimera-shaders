// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.shaderpack.PackProbe;
import net.chimera.testing.HeadlessVulkan;
import net.chimera.testing.HostBuffer;
import net.vulkanmod.vulkan.device.DeviceManager;
import net.vulkanmod.vulkan.memory.StagingBuffer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.BufferUtils;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.*;

/** The first fill of a pack's storage buffers, recorded on a headless device and read back. */
final class StorageBufferUploadTest {
    @Test
    void aBufferHoldsItsFileThenZeros(@TempDir Path root) throws IOException {
        HeadlessVulkan.assumeEnabled();
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.write(shaders.resolve("noise.bin"), new byte[] {1, 2, 3, 4, 5});
        Files.writeString(shaders.resolve("shaders.properties"),
                "bufferObject.0 = 12 noise.bin\nbufferObject.1 = 8\n");
        Files.writeString(shaders.resolve("composite.fsh"),
                "#version 120\nvoid main() { gl_FragColor = vec4(1.0); }\n");
        var plan = PackProbe.analyze(root).plan().advancedResources();
        VkPhysicalDeviceProperties before = DeviceManager.deviceProperties;
        List<HostBuffer> memory = new ArrayList<>();
        try (var gpu = new HeadlessVulkan.Device("Chimera storage buffer test", VK_QUEUE_GRAPHICS_BIT);
             MemoryStack stack = MemoryStack.stackPush()) {
            DeviceManager.deviceProperties = VkPhysicalDeviceProperties.calloc(stack);
            vkGetPhysicalDeviceProperties(gpu.physical(), DeviceManager.deviceProperties);
            try (HostBuffer staged = new HostBuffer(gpu, 64, VK_BUFFER_USAGE_TRANSFER_SRC_BIT)) {
                PackStorageBufferOwner owner = PackStorageBufferOwner.load(plan, shaders, 1, 1, Set.of(0, 1), bytes -> {
                    HostBuffer buffer = new HostBuffer(gpu, bytes, VK_BUFFER_USAGE_TRANSFER_DST_BIT);
                    MemoryUtil.memSet(buffer.mapped, 0xFF);
                    memory.add(buffer);
                    return storageIn(buffer);
                });
                StagingBuffer staging = stagingIn(staged);
                // something staged this frame already, so the contents don't start the buffer
                staging.copyBuffer(4, BufferUtils.createByteBuffer(4));
                VkCommandBuffer command = gpu.begin();
                assertTrue(owner.initialize(command, () -> staging));
                assertFalse(owner.initialize(command, () -> staging), "once per session");
                HostBuffer.hostReads(stack, command);
                gpu.submitAndWait(stack);
                assertArrayEquals(new byte[] {1, 2, 3, 4, 5, 0, 0, 0, 0, 0, 0, 0}, read(memory.get(0)));
                assertArrayEquals(new byte[8], read(memory.get(1)), "a buffer without a file");
            } finally {
                memory.forEach(HostBuffer::close);
            }
        } finally {
            DeviceManager.deviceProperties = before;
        }
    }

    private static byte[] read(HostBuffer buffer) {
        byte[] bytes = new byte[buffer.mapped.capacity()];
        buffer.mapped.get(0, bytes);
        return bytes;
    }

    /** A pack's buffer over {@code memory}, where VulkanMod would allocate its own. */
    private static PackStorageBuffer storageIn(HostBuffer memory) {
        return new PackStorageBuffer(memory.mapped.capacity()) {
            @Override
            protected void createBuffer(int size) {
                id = memory.buffer;
                bufferSize = size;
            }
        };
    }

    private static StagingBuffer stagingIn(HostBuffer memory) {
        return new StagingBuffer(memory.mapped.capacity()) {
            @Override
            protected void createBuffer(int size) {
                id = memory.buffer;
                bufferSize = size;
                data = BufferUtils.createPointerBuffer(1).put(0, MemoryUtil.memAddress(memory.mapped));
            }
        };
    }
}
