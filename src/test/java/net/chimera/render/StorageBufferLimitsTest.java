// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.shaderpack.PackAdvancedResourcePlan;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_FRAGMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT;

/**
 * Device limits are unsigned counts: AMD reports maxPerStageDescriptorStorageBuffers as 0xFFFFFFFF, which
 * a signed read would take as -1.
 */
final class StorageBufferLimitsTest {
    private static PackAdvancedResourcePlan.StorageBufferBinding buffer(int index, int stages) {
        return new PackAdvancedResourcePlan.StorageBufferBinding("gbuffers_terrain", "LightList", "", index, index,
                index, stages, 16, PackAdvancedResourcePlan.Status.SUPPORTED, List.of());
    }

    @Test
    void limitsAreUnsignedCounts() {
        List<PackAdvancedResourcePlan.StorageBufferBinding> bindings = List.of(
                buffer(0, VK_SHADER_STAGE_VERTEX_BIT),
                buffer(1, VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT),
                buffer(2, VK_SHADER_STAGE_FRAGMENT_BIT));
        // AMD's proprietary driver: 8 dynamic storage buffers per set, no per-stage limit
        assertNull(PackStorageBufferOwner.limitFailure("gbuffers_terrain", bindings, 8, 0xFFFFFFFF));
        // NVIDIA's limits
        assertNull(PackStorageBufferOwner.limitFailure("gbuffers_terrain", bindings, 16, 0x100000));
        // a device whose limits the program exceeds still refuses it
        assertEquals("STORAGE_BUFFER_STAGE_LIMIT:gbuffers_terrain",
                PackStorageBufferOwner.limitFailure("gbuffers_terrain", bindings, 8, 1));
        assertEquals("STORAGE_BUFFER_DESCRIPTOR_LIMIT:gbuffers_terrain",
                PackStorageBufferOwner.limitFailure("gbuffers_terrain", bindings, 2, 0xFFFFFFFF));
    }

    /**
     * A relative buffer the device cannot allocate at the new screen size keeps its old buffer, as
     * one past the device's range does, instead of throwing out of the frame.
     */
    @Test
    void aBufferTheDeviceCannotResizeKeepsItsOldOne() {
        List<Integer> recreated = new ArrayList<>();
        assertTrue(PackStorageBufferOwner.refit(0, 64, 1024, "8x8", recreated::add));
        assertEquals(List.of(64), recreated);
        assertFalse(PackStorageBufferOwner.refit(0, 2048, 1024, "8x8", recreated::add), "past the device range");
        assertEquals(List.of(64), recreated, "a size past the range never reaches the allocator");
        assertFalse(PackStorageBufferOwner.refit(0, 128, 1024, "8x8", bytes -> {
            throw new IllegalStateException("vmaCreateBuffer failed");
        }), "a failed allocation keeps the old buffer and does not throw");
    }

    /** Iris's ShaderPack reads the file a bufferObject names, and fails the load when the buffer can't hold it. */
    @Test
    void aBufferStartsWithThePackFileItNames(@TempDir Path shaders) throws IOException {
        Files.write(Files.createDirectories(shaders.resolve("data")).resolve("noise.bin"), new byte[] {1, 2, 3, 4, 5});
        assertArrayEquals(new byte[] {1, 2, 3, 4, 5},
                PackStorageBufferOwner.content(shaders, spec(8, "data/noise.bin")));
        assertEquals(5, PackStorageBufferOwner.content(shaders, spec(5, "/data/noise.bin")).length);
        assertEquals(0, PackStorageBufferOwner.content(shaders, spec(8, "")).length);
        assertEquals(0, PackStorageBufferOwner.content(shaders, spec(8, "data/gone.bin")).length);
        assertThrows(IOException.class, () -> PackStorageBufferOwner.content(shaders, spec(4, "data/noise.bin")));
    }

    private static PackAdvancedResourcePlan.BufferSpec spec(long size, String file) {
        return new PackAdvancedResourcePlan.BufferSpec(3, size, file, PackAdvancedResourcePlan.Status.SUPPORTED,
                List.of());
    }

    /**
     * A relative size whose product overflows a long is past every device's range. Wrapped, 2^62 bytes
     * a pixel at 1920x1080 would come to 0 and pass the range check.
     */
    @Test
    void aRelativeSizePastALongIsPastTheRange() {
        PackAdvancedResourcePlan.BufferSpec huge = new PackAdvancedResourcePlan.BufferSpec(0, 1L << 62, "", true,
                1.0F, 1.0F, PackAdvancedResourcePlan.Status.SUPPORTED, List.of());
        assertEquals(Long.MAX_VALUE, huge.bytes(1920, 1080));
        List<Integer> recreated = new ArrayList<>();
        assertFalse(PackStorageBufferOwner.refit(0, huge.bytes(1920, 1080), Integer.MAX_VALUE, "1920x1080",
                recreated::add));
        assertEquals(List.of(), recreated);
        PackAdvancedResourcePlan.BufferSpec half = new PackAdvancedResourcePlan.BufferSpec(0, 16, "", true,
                0.5F, 0.5F, PackAdvancedResourcePlan.Status.SUPPORTED, List.of());
        assertEquals(960L * 540 * 16, half.bytes(1920, 1080));
        // the session's logged totals saturate at Long.MAX_VALUE
        assertEquals(Long.MAX_VALUE, PackStorageBufferOwner.totalBytes(
                LongStream.of(huge.bytes(1920, 1080), half.bytes(1920, 1080))));
        assertEquals(48L, PackStorageBufferOwner.totalBytes(LongStream.of(16, 32)));
    }
}
