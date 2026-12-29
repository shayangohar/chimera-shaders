// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan11Features;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan12Features;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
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
    /**
     * An optional part of the device: {@code add} puts it on the create info and says whether it put on any, and
     * {@code refused} hears the VkResult of a device that wasn't made with it.
     */
    public record Part(BooleanSupplier add, IntConsumer refused) {}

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
     * one comes off and {@code create} runs again, until it makes a device or has failed without any.
     */
    public static int create(VkDeviceCreateInfo info, List<Part> parts, IntSupplier create) {
        Deque<Added> added = new ArrayDeque<>();
        for (Part part : parts) {
            DeviceRequest before = new DeviceRequest(info);
            if (part.add().getAsBoolean()) added.push(new Added(before, part));
        }
        int result = create.getAsInt();
        while (result != VK_SUCCESS && !added.isEmpty()) {
            Added last = added.pop();
            last.before().restore();
            last.part().refused().accept(result);
            result = create.getAsInt();
        }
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
