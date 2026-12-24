// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.vanilla;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.api.vertex.MutableVertexList;
import dev.engine_room.flywheel.lib.material.SimpleMaterial;
import dev.engine_room.flywheel.lib.model.QuadMesh;
import dev.engine_room.flywheel.lib.model.SingleMeshModel;
import dev.engine_room.flywheel.lib.model.part.ModelTree;
import dev.engine_room.flywheel.lib.vertex.FullVertexView;
import java.util.List;
import java.util.Map;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.joml.Vector4fc;
import org.junit.jupiter.api.Test;

/** A model in one mesh has every part where the game's own model parts rest. */
final class RestingModelTest {
    private static final PartPose LID = PartPose.offsetAndRotation(8, 9, 1, 0.3F, 0.5F, -0.7F);
    private static final PartPose LOCK = PartPose.offsetAndRotation(-2, 4, 6, -1.1F, 0.2F, 0.4F);

    @Test
    void everyPartIsWhereItRests() {
        ModelTree tree = new ModelTree(model(1), PartPose.ZERO, Map.of(
                "lid", new ModelTree(model(2), LID, Map.of("lock", new ModelTree(model(3), LOCK, Map.of()))),
                "empty", new ModelTree(null, LOCK, Map.of())));

        FullVertexView written = RestingModel.atRest(tree);

        assertEquals(12, written.vertexCount());
        PoseStack poses = new PoseStack();
        assertPart(written, 0, 1, poses);
        rest(LID, poses);
        assertPart(written, 4, 2, poses);
        rest(LOCK, poses);
        assertPart(written, 8, 3, poses);
    }

    private static void rest(PartPose pose, PoseStack poses) {
        ModelPart part = new ModelPart(List.of(), Map.of());
        part.loadPose(pose);
        part.translateAndRotate(poses);
    }

    private static void assertPart(FullVertexView written, int first, int size, PoseStack poses) {
        for (int i = 0; i < 4; i++) {
            Vector3f at = poses.last().pose().transformPosition(corner(i, size));
            assertEquals(at.x, written.x(first + i), 1e-5F);
            assertEquals(at.y, written.y(first + i), 1e-5F);
            assertEquals(at.z, written.z(first + i), 1e-5F);
            Vector3f normal = poses.last().normal().transform(new Vector3f(0, 0, 1));
            assertEquals(normal.x, written.normalX(first + i), 0.02F);
            assertEquals(normal.y, written.normalY(first + i), 0.02F);
            assertEquals(normal.z, written.normalZ(first + i), 0.02F);
            assertEquals(size + i / 8F, written.u(first + i), "the texture stays");
        }
    }

    private static Vector3f corner(int i, int size) {
        return new Vector3f(i == 1 || i == 2 ? size : 0, i > 1 ? size : 0, 0.25F);
    }

    private static Model model(int size) {
        return new SingleMeshModel(new Square(size), SimpleMaterial.builder().build());
    }

    /** Faces +z. */
    private record Square(int size) implements QuadMesh {
        @Override
        public int vertexCount() {
            return 4;
        }

        @Override
        public void write(MutableVertexList square) {
            for (int i = 0; i < 4; i++) {
                Vector3f at = corner(i, size);
                square.x(i, at.x);
                square.y(i, at.y);
                square.z(i, at.z);
                square.u(i, size + i / 8F);
                square.normalX(i, 0);
                square.normalY(i, 0);
                square.normalZ(i, 1);
            }
        }

        @Override
        public Vector4fc boundingSphere() {
            return new Vector4f();
        }
    }
}
