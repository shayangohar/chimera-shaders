// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import java.lang.reflect.Field;
import java.util.List;
import net.chimera.render.shader.ChimeraTerrainPipelines;
import net.chimera.shaderpack.TerrainShadingDirectives;
import net.chimera.testing.AppliedMixins;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The colours of a block quad drawn outside chunk meshes, such as a falling block's. */
final class BufferBuilderSeparateAoTest {
    private static final float[] OCCLUSION = {0.25F, 0.5F, 0.75F, 1.0F};
    /** The tint by each corner's occlusion. */
    private static final int[] SHADED = {0xFF3F1F0F, 0xFF7F3F1F, 0xFFBF5F2F, 0xFFFF7F3F};
    private static final int[] TINT = {0xFFFF7F3F, 0xFFFF7F3F, 0xFFFF7F3F, 0xFFFF7F3F};
    private static Class<?> builder;

    @BeforeAll
    static void apply() throws Exception {
        // VulkanMod's writes the vertices
        builder = new AppliedMixins(List.of("net.vulkanmod.mixin.render.vertex.BufferBuilderM",
                "net.chimera.mixin.ChimeraBufferBuilderSeparateAoMixin"))
                .load("com.mojang.blaze3d.vertex.BufferBuilder");
    }

    @Test
    void aSeparateAoPackTakesTheOcclusionOut() throws Exception {
        assertArrayEquals(TINT, colours(true, true));
    }

    @Test
    void anotherPackKeepsIt() throws Exception {
        assertArrayEquals(SHADED, colours(false, true));
    }

    @Test
    void theGameKeepsItWhileThePackDoesNotDraw() throws Exception {
        assertArrayEquals(SHADED, colours(true, false));
    }

    /** One quad's corner colours, ARGB. */
    private static int[] colours(boolean separateAo, boolean packDraws) throws Exception {
        set("shading", new TerrainShadingDirectives(true, separateAo, List.of()));
        set("extendedMode", packDraws);
        float[] occlusion = OCCLUSION.clone();
        try (ByteBufferBuilder buffer = new ByteBufferBuilder(256)) {
            VertexConsumer into = (VertexConsumer) builder.getConstructor(ByteBufferBuilder.class,
                    VertexFormat.Mode.class, VertexFormat.class)
                    .newInstance(buffer, VertexFormat.Mode.QUADS, DefaultVertexFormat.BLOCK);
            into.putBulkData(new PoseStack().last(), new BakedQuad(new int[32], 0, Direction.UP, null, true),
                    occlusion, 1.0F, 0.5F, 0.25F, 1.0F, new int[4], 0, false);
            assertArrayEquals(OCCLUSION, occlusion, "the caller's own array");
            try (MeshData mesh = (MeshData) builder.getMethod("buildOrThrow").invoke(into)) {
                int[] colours = new int[4];
                VertexFormat format = DefaultVertexFormat.BLOCK;
                for (int corner = 0; corner < colours.length; corner++) {
                    colours[corner] = mesh.vertexBuffer().getInt(corner * format.getVertexSize()
                            + format.getOffset(VertexFormatElement.COLOR));
                }
                return colours;
            }
        }
    }

    private static void set(String field, Object value) throws ReflectiveOperationException {
        Field state = ChimeraTerrainPipelines.class.getDeclaredField(field);
        state.setAccessible(true);
        state.set(null, value);
    }
}
