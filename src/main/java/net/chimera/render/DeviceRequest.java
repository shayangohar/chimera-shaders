// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan11Features;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan12Features;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.IntSupplier;

import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.system.MemoryUtil.memByteBuffer;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;
import static org.lwjgl.vulkan.VK12.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_1_FEATURES;
import static org.lwjgl.vulkan.VK12.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES;

/**
 * The device the game asks for before an optional part goes in, to go back to where a driver offers that part and
 * then refuses it. It keeps the create info, and so its extensions, queues and chain, and the two core feature
 * structs a part may write to.
 */
public final class DeviceRequest {
    /** An optional part of the device. */
    public interface Part {
        /** Puts it on the create info; whether it put on any. */
        boolean add();

        /** The driver made no device with it, and it is off the create info. */
        void refused(int result);

        /** A device stands, {@code blamed} where it only did once this came off; not told where none does. */
        void settled(boolean blamed);
    }

    private record Added(DeviceRequest before, Part part) {}

    private record Kept(long address, byte[] bytes) {}

    private final List<Kept> kept = new ArrayList<>();

    private DeviceRequest(VkDeviceCreateInfo info) {
        keep(info.address(), VkDeviceCreateInfo.SIZEOF);
        keep(DeviceFeatureChain.find(info.pNext(), VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_1_FEATURES),
                VkPhysicalDeviceVulkan11Features.SIZEOF);
        keep(DeviceFeatureChain.find(info.pNext(), VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES),
                VkPhysicalDeviceVulkan12Features.SIZEOF);
    }

    /**
     * What {@code create} returns with {@code parts} put on {@code info} in their order. Where that fails, the last
     * one comes off and {@code create} runs again, until it makes a device or has failed without any. The one that came
     * off last is then to blame, as the device stands without it and those before it may have come off for nothing.
     * Where none is made even so, no part is cleared: one of them may have broken the driver for the requests after it,
     * and asked for again would keep the game from starting for good.
     */
    public static int create(VkDeviceCreateInfo info, List<Part> parts, IntSupplier create) {
        Deque<Added> added = new ArrayDeque<>();
        List<Part> asked = new ArrayList<>();
        for (Part part : parts) {
            DeviceRequest before = new DeviceRequest(info);
            if (!part.add()) continue;
            added.push(new Added(before, part));
            asked.add(part);
        }
        Part off = null;
        int result = create.getAsInt();
        while (result != VK_SUCCESS && !added.isEmpty()) {
            Added last = added.pop();
            last.before().restore();
            off = last.part();
            off.refused(result);
            result = create.getAsInt();
        }
        if (result != VK_SUCCESS) return result;
        for (Part part : asked) part.settled(part == off);
        return result;
    }

    private void keep(long address, int size) {
        if (address == NULL) return;
        byte[] bytes = new byte[size];
        memByteBuffer(address, size).get(bytes);
        kept.add(new Kept(address, bytes));
    }

    private void restore() {
        kept.forEach(struct -> memByteBuffer(struct.address(), struct.bytes().length).put(struct.bytes()));
    }
}
