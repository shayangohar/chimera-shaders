// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.vulkanmod.vulkan.Synchronization;
import net.vulkanmod.vulkan.device.DeviceManager;
import net.vulkanmod.vulkan.queue.CommandPool;
import net.vulkanmod.vulkan.queue.TransferQueue;

/**
 * Buffer copies gathered into one submission to VulkanMod's transfer queue. VulkanMod waits for it before it submits
 * the frame, as for its own uploads, so the frame's draws read what was copied.
 */
public final class Uploads {
    private CommandPool.CommandBuffer commands;

    public void copy(long source, long sourceOffset, long target, long targetOffset, long bytes) {
        if (commands == null) commands = DeviceManager.getTransferQueue().beginCommands();
        TransferQueue.uploadBufferCmd(commands.getHandle(), source, sourceOffset, target, targetOffset, bytes);
    }

    public void submit() {
        if (commands == null) return;
        DeviceManager.getTransferQueue().submitCommands(commands);
        Synchronization.INSTANCE.addCommandBuffer(commands);
        commands = null;
    }
}
