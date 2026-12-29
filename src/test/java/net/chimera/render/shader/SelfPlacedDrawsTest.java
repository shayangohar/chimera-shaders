// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.shaders.Uniform;
import java.util.ArrayList;
import java.util.List;
import net.vulkanmod.vulkan.shader.CustomUniformMatrices;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

final class SelfPlacedDrawsTest {
    private static final Matrix4f VIEW = new Matrix4f().rotateY(0.7F).translate(3, -2, 5);
    private static final Matrix4f LENS = new Matrix4f().perspective(1.2F, 1.6F, 0.05F, 300);
    private final Uniform modelView = new Uniform("ModelViewMat", Uniform.UT_MAT4, 16, null);
    private final Uniform projection = new Uniform("ProjMat", Uniform.UT_MAT4, 16, null);
    private final Uniform chunkOffset = new Uniform("ChunkOffset", Uniform.UT_FLOAT3, 3, null);

    @BeforeEach
    void set() {
        modelView.set(VIEW);
        projection.set(LENS);
        chunkOffset.set(0F, 0F, 0F);
    }

    @AfterEach
    void free() {
        modelView.close();
        projection.close();
        chunkOffset.close();
    }

    @Test
    void aDrawWithoutAnOffsetStandsWhereTheMatricesPutIt() {
        for (Uniform offset : new Uniform[] {null, chunkOffset}) {
            List<Matrix4f> drawn = new ArrayList<>();
            SelfPlacedDraws.draw(modelView, projection, offset, (place, lens) -> {
                drawn.add(place);
                drawn.add(lens);
            });
            assertEquals(List.of(VIEW, LENS), drawn);
        }
    }

    /** VulkanMod leaves the matrix it drew with in the shader, so a mod's next section would add to it. */
    @Test
    void sectionsDrawnInTurnEachStandAtTheirOwnOffset() {
        for (Vector3f offset : List.of(new Vector3f(16, 0, -32), new Vector3f(-16, 64, 0))) {
            chunkOffset.set(offset);
            SelfPlacedDraws.draw(modelView, projection, chunkOffset, (place, lens) -> {
                assertTrue(new Matrix4f(VIEW).translate(offset).equals(place, 1e-4F), "placed by its offset");
                assertEquals(new Vector3f(), offset(), "a shader that reads the offset must not add it again");
                modelView.set(place);
            });
            assertEquals(offset, offset());
            assertEquals(VIEW, matrix());
        }
    }

    @Test
    void aDrawThatFailsLeavesTheUniformsAsTheModSetThem() {
        chunkOffset.set(1F, 2F, 3F);
        assertThrows(IllegalStateException.class, () -> SelfPlacedDraws.draw(modelView, projection, chunkOffset,
                (place, lens) -> {
                    modelView.set(place);
                    throw new IllegalStateException("a failed draw");
                }));
        assertEquals(new Vector3f(1, 2, 3), offset());
        assertEquals(VIEW, matrix());
    }

    private Vector3f offset() {
        return new Vector3f(0, chunkOffset.getFloatBuffer());
    }

    private Matrix4f matrix() {
        Matrix4f matrix = new Matrix4f();
        CustomUniformMatrices.copy(modelView, matrix, "ModelViewMat");
        return matrix;
    }
}
