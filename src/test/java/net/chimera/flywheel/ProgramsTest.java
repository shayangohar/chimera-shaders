// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT;

import java.util.List;
import net.chimera.render.shader.HostPipelineLayout;
import net.chimera.shaderpack.PackDescriptorLayout;
import net.vulkanmod.vulkan.shader.descriptor.UBO;
import org.junit.jupiter.api.Test;

final class ProgramsTest {
    /** VulkanMod sends each buffer's offset in list order and Vulkan reads them by binding. */
    @Test
    void theBuffersOfAPackWithStorageBuffersKeepTheOrderOfTheirBindings() {
        PackDescriptorLayout pack = new PackDescriptorLayout(
                List.of(new PackDescriptorLayout.UniformBlock(0, VK_SHADER_STAGE_VERTEX_BIT, 16, List.of())),
                List.of(new PackDescriptorLayout.StorageBuffer(2, VK_SHADER_STAGE_VERTEX_BIT, 16, 0)),
                List.of(new PackDescriptorLayout.ImageSlot(1, "sampler2D", "Sampler0", 0)), null);
        PackDescriptorLayout instanced = Programs.withInstanceBuffers(pack, 3, VK_SHADER_STAGE_VERTEX_BIT,
                FlwUniform.BYTES);
        assertEquals(List.of(0, 2, 3, 4, 5, 6, 7, 8), HostPipelineLayout.uniformBuffers(instanced,
                HostPipelineLayout.UniformSource.HOST_ONLY).stream().map(UBO::getBinding).toList());
    }
}
