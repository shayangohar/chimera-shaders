// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan11Features;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan12Features;

import java.util.ArrayList;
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
     * What {@code create} returns with the parts {@code add} puts on {@code info}; where that fails, {@code refused}
     * hears the VkResult and {@code create} runs once more without them. {@code add} says whether it added any.
     */
    public static int create(VkDeviceCreateInfo info, BooleanSupplier add, IntSupplier create, IntConsumer refused) {
        DeviceRequest plain = new DeviceRequest(info);
        boolean added = add.getAsBoolean();
        int result = create.getAsInt();
        if (result == VK_SUCCESS || !added) return result;
        plain.restore();
        refused.accept(result);
        return create.getAsInt();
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
