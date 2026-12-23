// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.*;

import java.nio.ByteBuffer;
import java.util.List;
import net.chimera.render.shader.GlslCompiler;
import net.chimera.testing.GpuDraw;
import net.chimera.testing.HeadlessVulkan;
import net.chimera.testing.HostBuffer;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.VkCommandBuffer;

/** A pack's converted terrain stage draws a ship's sections, moved by the draw's record. */
final class ShipTerrainStageTest {
    private static final String FRAGMENT = """
            #version 460
            layout(location = 0) in vec3 shown;
            layout(location = 0) out vec4 colour;
            void main() {
                colour = vec4(shown, 1.0);
            }
            """;

    @Test
    void everyTerrainStageDrawsShips() {
        for (String stage : InstancedTerrainStageTest.stages()) {
            String ship = ShipTerrainStage.of(stage, 7);
            assertFalse(ship.contains("round(ChunkOffset"), "no chunk offset");
            compile(ship, Shaderc.shaderc_glsl_vertex_shader);
        }
    }

    @Test
    void aShipWritesItsOwnMotion() {
        var fields = List.of(new PackDescriptorLayout.Field("mat4", "MVP"),
                new PackDescriptorLayout.Field("mat4", "LightMVP"),
                new PackDescriptorLayout.Field("vec4", "ChimeraCameraFraction"),
                new PackDescriptorLayout.Field("vec4", "ChimeraTexCoordShrink"));
        for (String stage : InstancedTerrainStageTest.stages()) {
            if (!stage.contains("LightMVP")) continue;
            var written = ShipTerrainStage.withMotion(ShipTerrainStage.of(stage, 7),
                    "#version 460\nvoid main() {}\n", fields, 0);
            assertTrue(written.vertex().contains("chimeraLastWorldPosition(), 1.0)"));
            compile(written.vertex(), Shaderc.shaderc_glsl_vertex_shader);
            compile(written.fragment(), Shaderc.shaderc_glsl_fragment_shader);
        }
    }

    @Test
    void anotherStageIsRefused() {
        assertThrows(IllegalStateException.class, () -> ShipTerrainStage.of("#version 450\nvoid main() {}\n", 0));
    }

    /** A quarter turn about z and a step aside: the block at (1, 3) in the section stands at (-2, 1) in the world. */
    @Test
    void aSectionStandsWhereItsRecordPutsIt() {
        HeadlessVulkan.assumeEnabled();
        assertColour(0xFF0000, drawn("vec3(1.0, 0.0, 0.0)", -1.5F, 1.5F));
        assertColour(0x000000, drawn("vec3(1.0, 0.0, 0.0)", 1.5F, 3.5F), "where it stands in its section");
        // the face looks along the section's x, which is now the world's y
        assertColour(0x80FF80, drawn("chimeraNormalValue() * 0.5 + 0.5", -1.5F, 1.5F));
        // every corner agrees on the block's centre
        assertColour(0x689780, drawn("(chimeraWorldPosition() + chimeraMidBlockValue().xyz / 64.0) / 16.0 + 0.5",
                -1.5F, 1.5F));
        String light = "vec3(chimeraTexCoord1Value().xy / 255.0, 0.0)";
        assertColour(0x507800, drawn(light, -1.5F, 1.5F), "half the sky light, all of the block light");
        assertColour(0xA07800, drawn(light, -1.5F, 1.5F, 160), "the block light of where it stands");
        // last frame it stood two blocks lower
        assertColour(0x006000, drawn("vec3(0.0, chimeraLastWorldPosition().y - chimeraWorldPosition().y, 0.0)"
                + " * -0.1882353", -1.5F, 1.5F));
    }

    /** To within a step of rounding. */
    private static void assertColour(int expected, int actual) {
        assertColour(expected, actual, "");
    }

    private static void assertColour(int expected, int actual, String message) {
        for (int shift = 0; shift < 24; shift += 8) {
            assertEquals(expected >> shift & 0xFF, actual >> shift & 0xFF, 1,
                    message + " " + Integer.toHexString(actual));
        }
    }

    /** The colour at a point of a world 16 blocks square around the camera, with {@code shown} as the block's. */
    private static int drawn(String shown, float x, float y) {
        return drawn(shown, x, y, 0);
    }

    private static int drawn(String shown, float x, float y, float blockLight) {
        String vertex = ShipTerrainStage.of("#version 460\n" + GlslVertexPreambles.MODERN_TERRAIN_VERTEX_PREAMBLE + """
                layout(location = 0) out vec3 shown;
                void main() {
                    shown = %s;
                    gl_Position = vec4(chimeraWorldPosition().xy / 8.0, 0.5, 1.0);
                }
                """.formatted(shown), 1);
        int size = 64;
        try (HeadlessVulkan.Device gpu = new HeadlessVulkan.Device("Chimera ship test", VK_QUEUE_GRAPHICS_BIT);
             GpuDraw target = new GpuDraw(gpu, size, size);
             HostBuffer view = new HostBuffer(gpu, 160, VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
             HostBuffer records = new HostBuffer(gpu, 2 * ShipTerrainStage.RECORD_BYTES,
                     VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
             HostBuffer vertices = new HostBuffer(gpu, 4 * 36, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
             HostBuffer indices = new HostBuffer(gpu, 6 * 4, VK_BUFFER_USAGE_INDEX_BUFFER_BIT);
             HostBuffer pixels = new HostBuffer(gpu, size * size * 4, VK_BUFFER_USAGE_TRANSFER_DST_BIT)) {
            MemoryUtil.memSet(view.mapped, 0);
            // the second record, so the draw's first instance has to pick it
            record(records.mapped, ShipTerrainStage.RECORD_BYTES, blockLight);
            for (int corner = 0; corner < 4; corner++) corner(vertices.mapped, corner);
            for (int index : new int[] {0, 1, 2, 0, 2, 3}) indices.mapped.putInt(index);
            var pipeline = target.pipeline(compiled(vertex, Shaderc.shaderc_glsl_vertex_shader),
                    compiled(FRAGMENT, Shaderc.shaderc_glsl_fragment_shader), 36,
                    new int[] {VK_FORMAT_R16G16B16A16_SINT, VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_R16G16_UINT,
                            VK_FORMAT_R32_SINT, VK_FORMAT_R16G16_UINT, VK_FORMAT_R32_SINT, VK_FORMAT_R8G8B8A8_SNORM},
                    new int[] {0, 8, 12, 16, 20, 24, 28}, false,
                    VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER);
            pipeline.descriptors.writeBuffer(0, view);
            pipeline.descriptors.writeBuffer(1, records);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkCommandBuffer command = gpu.begin();
                target.begin(stack, command, 0, 0, 0, 1);
                pipeline.draw(stack, command, vertices, indices, 6, 1, 0, 0, 1);
                target.end(command);
                vkCmdCopyImageToBuffer(command, target.colour.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        pixels.buffer, target.colour.region(stack));
                HostBuffer.hostReads(stack, command);
                gpu.submitAndWait(stack);
            }
            int at = ((int) ((8 - y) * size / 16) * size + (int) ((x + 8) * size / 16)) * 4;
            return (pixels.mapped.get(at) & 0xFF) << 16 | (pixels.mapped.get(at + 1) & 0xFF) << 8
                    | pixels.mapped.get(at + 2) & 0xFF;
        }
    }

    /** x becomes y and y becomes -x, then 2 along x; positions are stored 4 less than they are. */
    private static void record(ByteBuffer records, int at, float blockLight) {
        float[] now = {0, -1, 0, 2 - 4, 1, 0, 0, 4, 0, 0, 1, 4};
        float[] last = {0, -1, 0, 2 - 4, 1, 0, 0, 2, 0, 0, 1, 4};
        for (int i = 0; i < 12; i++) records.putFloat(at + i * 4, now[i]).putFloat(at + 48 + i * 4, last[i]);
        records.putFloat(at + 96, 0.5F).putFloat(at + 100, blockLight);
    }

    /** The face of the block at (1, 3, 0) whose normal says x, so that the turn shows. */
    private static void corner(ByteBuffer vertices, int corner) {
        int x = corner == 1 || corner == 2 ? 2 : 1;
        int y = corner > 1 ? 4 : 3;
        int at = corner * 36;
        int light = 80 | 240 << 8;
        vertices.putShort(at, (short) ((x - 4) * 2048)).putShort(at + 2, (short) ((y - 4) * 2048))
                .putShort(at + 4, (short) (-4 * 2048)).putShort(at + 6, (short) light);
        int toCentreX = x == 1 ? 32 : -32;
        int toCentreY = y == 3 ? 32 : -32;
        vertices.putInt(at + 24, toCentreX & 0xFF | (toCentreY & 0xFF) << 8);
        vertices.put(at + 28, (byte) 127);
    }

    private static void compile(String source, int kind) {
        MemoryUtil.memFree(compiled(source, kind));
    }

    private static ByteBuffer compiled(String source, int kind) {
        return GlslCompiler.compile("ship", source, kind, GlslCompiler.Settings.OPTIMIZED);
    }
}
