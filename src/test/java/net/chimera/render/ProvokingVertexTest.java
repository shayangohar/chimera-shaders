// SPDX-License-Identifier: LGPL-3.0-only
package net.chimera.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.lwjgl.vulkan.EXTProvokingVertex.VK_PROVOKING_VERTEX_MODE_LAST_VERTEX_EXT;
import static org.lwjgl.vulkan.EXTProvokingVertex.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROVOKING_VERTEX_FEATURES_EXT;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_INDEX_BUFFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_QUEUE_GRAPHICS_BIT;
import static org.lwjgl.vulkan.VK10.vkCmdCopyImageToBuffer;
import static org.lwjgl.vulkan.VK12.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_1_FEATURES;

import java.nio.ByteBuffer;
import java.util.List;
import net.chimera.render.shader.GlslCompiler;
import net.chimera.testing.GpuDraw;
import net.chimera.testing.HeadlessVulkan;
import net.chimera.testing.HostBuffer;
import org.junit.jupiter.api.Test;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.EXTProvokingVertex;
import org.lwjgl.vulkan.VkBaseOutStructure;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceProvokingVertexFeaturesEXT;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan11Features;
import org.lwjgl.vulkan.VkPipelineRasterizationProvokingVertexStateCreateInfoEXT;
import org.lwjgl.vulkan.VkPipelineRasterizationStateCreateInfo;

/** A flat varying takes the last vertex of its triangle once a pipeline asks for OpenGL's provoking vertex. */
final class ProvokingVertexTest {
    private static final int SIZE = 4;

    @Test
    void theDeviceAsksForLastVertexModeOnItsChain() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDeviceCreateInfo info = VkDeviceCreateInfo.calloc(stack).sType$Default()
                    .pNext(VkPhysicalDeviceVulkan11Features.calloc(stack).sType$Default());
            ProvokingVertex.enable(info, stack);
            assertTrue(VkPhysicalDeviceProvokingVertexFeaturesEXT.create(DeviceFeatureChain.find(info.pNext(),
                    VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROVOKING_VERTEX_FEATURES_EXT)).provokingVertexLast());
            assertTrue(DeviceFeatureChain.find(info.pNext(), VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_1_FEATURES)
                    != MemoryUtil.NULL, "the host's struct stays on the chain");
            ProvokingVertex.enable(info, stack);
            assertEquals(2, length(info.pNext()), "a second ask merges into the struct already there");
        }
    }

    @Test
    void aPipelineKeepsWhatItsRasterizationStateAlreadyChained() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long earlier = VkPhysicalDeviceVulkan11Features.calloc(stack).sType$Default().address();
            VkPipelineRasterizationStateCreateInfo raster = VkPipelineRasterizationStateCreateInfo.calloc(stack)
                    .sType$Default().pNext(earlier);
            ProvokingVertex.chainLast(raster, stack);
            VkPipelineRasterizationProvokingVertexStateCreateInfoEXT mode =
                    VkPipelineRasterizationProvokingVertexStateCreateInfoEXT.create(raster.pNext());
            assertEquals(
                    EXTProvokingVertex.VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_PROVOKING_VERTEX_STATE_CREATE_INFO_EXT,
                    mode.sType());
            assertEquals(VK_PROVOKING_VERTEX_MODE_LAST_VERTEX_EXT, mode.provokingVertexMode());
            assertEquals(earlier, mode.pNext());
        }
    }

    private static int length(long next) {
        int count = 0;
        for (VkBaseOutStructure at = next == MemoryUtil.NULL ? null : VkBaseOutStructure.create(next); at != null;
                at = at.pNext()) {
            count++;
        }
        return count;
    }

    @Test
    void aFlatColourComesFromTheLastVertexAsInOpenGL() {
        HeadlessVulkan.assumeEnabled();
        boolean[] offered = new boolean[1];
        HeadlessVulkan.Creation lastVertex = new HeadlessVulkan.Creation() {
            @Override
            public int createDevice(VkPhysicalDevice physical, VkDeviceCreateInfo create, PointerBuffer out) {
                if (offered[0]) ProvokingVertex.enable(create, MemoryStack.stackGet());
                return HeadlessVulkan.Creation.super.createDevice(physical, create, out);
            }
        };
        try (HeadlessVulkan.Device gpu = new HeadlessVulkan.Device("Chimera provoking vertex test",
                VK_QUEUE_GRAPHICS_BIT, List.of(), physical -> {
                    offered[0] = ProvokingVertex.offersLast(physical);
                    return offered[0] ? List.of(ProvokingVertex.EXTENSION) : List.of();
                }, lastVertex)) {
            assumeTrue(offered[0], "the device offers no last-vertex mode");
            try (GpuDraw target = new GpuDraw(gpu, SIZE, SIZE)) {
                assertEquals(0xFF0000, draw(gpu, target), "Vulkan's own rule: the first vertex");
                target.rasterization(raster -> ProvokingVertex.chainLast(raster, MemoryStack.stackGet()));
                assertEquals(0x0000FF, draw(gpu, target), "OpenGL's: the last");
            }
        }
    }

    /** One triangle over the whole target, red, green and blue at its corners in order; its colour, as 0xRRGGBB. */
    private static int draw(HeadlessVulkan.Device gpu, GpuDraw target) {
        ByteBuffer vertex = GlslCompiler.compile("flat.vert", """
                #version 460
                layout(location = 0) in vec2 position;
                layout(location = 1) in vec4 colour;
                layout(location = 0) flat out vec4 tint;
                void main() {
                    tint = colour;
                    gl_Position = vec4(position, 0.5, 1.0);
                }
                """, Shaderc.shaderc_glsl_vertex_shader, GlslCompiler.Settings.PLAIN);
        ByteBuffer fragment = GlslCompiler.compile("flat.frag", """
                #version 460
                layout(location = 0) flat in vec4 tint;
                layout(location = 0) out vec4 colour;
                void main() {
                    colour = tint;
                }
                """, Shaderc.shaderc_glsl_fragment_shader, GlslCompiler.Settings.PLAIN);
        try (HostBuffer vertices = new HostBuffer(gpu, 36, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
             HostBuffer indices = new HostBuffer(gpu, 12, VK_BUFFER_USAGE_INDEX_BUFFER_BIT);
             HostBuffer pixels = new HostBuffer(gpu, SIZE * SIZE * 4, VK_BUFFER_USAGE_TRANSFER_DST_BIT);
             MemoryStack stack = MemoryStack.stackPush()) {
            // counter-clockwise with y up, as the target's viewport has it, and large enough to cover it
            float[][] corners = {{-3, -1}, {3, -1}, {0, 5}};
            int[] colours = {0xFF0000FF, 0x00FF00FF, 0x0000FFFF};
            for (int i = 0; i < 3; i++) {
                vertices.mapped.putFloat(i * 12, corners[i][0]).putFloat(i * 12 + 4, corners[i][1]);
                vertices.mapped.put(i * 12 + 8, (byte) (colours[i] >>> 24)).put(i * 12 + 9, (byte) (colours[i] >>> 16))
                        .put(i * 12 + 10, (byte) (colours[i] >>> 8)).put(i * 12 + 11, (byte) colours[i]);
                indices.mapped.putInt(i * 4, i);
            }
            GpuDraw.Pipeline pipeline = target.pipeline(vertex, fragment, 12,
                    new int[] {VK_FORMAT_R32G32_SFLOAT, VK_FORMAT_R8G8B8A8_UNORM}, new int[] {0, 8}, false,
                    VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER);
            VkCommandBuffer command = gpu.begin();
            target.begin(stack, command, 0, 0, 0, 1);
            pipeline.draw(stack, command, vertices, indices, 3, 1, 0, 0, 0);
            target.end(command);
            vkCmdCopyImageToBuffer(command, target.colour.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    pixels.buffer, target.colour.region(stack));
            HostBuffer.hostReads(stack, command);
            gpu.submitAndWait(stack);
            int at = (SIZE * SIZE / 2 + SIZE / 2) * 4;
            return (pixels.mapped.get(at) & 0xFF) << 16 | (pixels.mapped.get(at + 1) & 0xFF) << 8
                    | pixels.mapped.get(at + 2) & 0xFF;
        } finally {
            MemoryUtil.memFree(vertex);
            MemoryUtil.memFree(fragment);
        }
    }
}
