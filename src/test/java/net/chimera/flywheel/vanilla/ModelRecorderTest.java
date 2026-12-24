// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.vanilla;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.engine_room.flywheel.lib.vertex.FullVertexView;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.Direction;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

/** A model in one mesh has every visible part where the game's own code would draw it. */
final class ModelRecorderTest {
    private static final PartPose LID = PartPose.offsetAndRotation(8, 9, 1, 0.3F, 0.5F, -0.7F);
    private static final PartPose LOCK = PartPose.offsetAndRotation(-2, 4, 6, -1.1F, 0.2F, 0.4F);

    @Test
    void everyPartIsWhereItRests() {
        ModelPart lock = part(3, LOCK, Map.of());
        ModelPart hidden = part(4, LOCK, Map.of());
        hidden.visible = false;
        ModelPart lid = part(2, LID, Map.of("lock", lock));
        ModelPart root = part(1, PartPose.ZERO, Map.of("lid", lid, "hidden", hidden));

        FullVertexView written = new ModelRecorder().draw(root).vertices();

        assertEquals(12, written.vertexCount());
        PoseStack poses = new PoseStack();
        assertFace(written, 0, 1, poses);
        lid.translateAndRotate(poses);
        assertFace(written, 4, 2, poses);
        lock.translateAndRotate(poses);
        assertFace(written, 8, 3, poses);
    }

    /** VulkanMod's own bulk path would hand the colour over with red and blue swapped. */
    @Test
    void aBakedQuadKeepsItsColourAndItsTint() {
        int[] corners = new int[4 * 8];
        for (int i = 0; i < 4; i++) {
            corners[i * 8] = Float.floatToRawIntBits(i);
            corners[i * 8 + 3] = 0xFF4080FF; // red 255, green 128, blue 64
            corners[i * 8 + 4] = Float.floatToRawIntBits(i / 8F);
        }
        PoseStack poses = new PoseStack();
        poses.translate(0, 5, 0);
        ModelRecorder recorder = new ModelRecorder();
        recorder.putBulkData(poses.last(), new BakedQuad(corners, 0, Direction.UP, null, true), 0.5F, 1, 1, 1, 0, 0,
                true);

        FullVertexView written = recorder.vertices();

        assertEquals(4, written.vertexCount());
        for (int i = 0; i < 4; i++) {
            assertEquals(i, written.x(i));
            assertEquals(5, written.y(i));
            assertEquals(i / 8F, written.u(i));
            assertEquals(1, written.normalY(i), 0.01F);
            assertEquals(0.5F, written.r(i), 0.01F);
            assertEquals(128 / 255F, written.g(i), 0.01F);
            assertEquals(64 / 255F, written.b(i), 0.01F);
            assertEquals(1, written.a(i));
        }
    }

    /** {@code size} blocks wide from the part's corner, with only the face towards +z. */
    private static ModelPart part(int size, PartPose pose, Map<String, ModelPart> children) {
        int pixels = size * 16;
        ModelPart part = new ModelPart(List.of(new ModelPart.Cube(0, 0, 0, 0, 0, pixels, pixels, pixels, 0, 0, 0,
                false, 256, 256, EnumSet.of(Direction.SOUTH))), children);
        part.loadPose(pose);
        return part;
    }

    private static void assertFace(FullVertexView written, int first, int size, PoseStack poses) {
        Vector3f centre = new Vector3f();
        float u = 0;
        for (int i = first; i < first + 4; i++) {
            centre.add(written.x(i) / 4, written.y(i) / 4, written.z(i) / 4);
            u += written.u(i) / 4;
            Vector3f normal = poses.last().normal().transform(new Vector3f(0, 0, 1));
            assertEquals(normal.x, written.normalX(i), 0.02F);
            assertEquals(normal.y, written.normalY(i), 0.02F);
            assertEquals(normal.z, written.normalZ(i), 0.02F);
        }
        Vector3f expected = poses.last().pose().transformPosition(new Vector3f(size / 2F, size / 2F, size));
        assertEquals(0, expected.distance(centre), 1e-4F);
        // the last of the four sides on the texture, each as wide as the cube
        assertEquals(size * 16 * 3.5F / 256, u, 1e-4F);
    }
}
