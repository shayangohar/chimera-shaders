// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.vanilla;

import dev.engine_room.flywheel.api.model.Mesh;
import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.lib.memory.MemoryBlock;
import dev.engine_room.flywheel.lib.model.SimpleQuadMesh;
import dev.engine_room.flywheel.lib.model.SingleMeshModel;
import dev.engine_room.flywheel.lib.model.part.ModelTree;
import dev.engine_room.flywheel.lib.model.part.ModelTrees;
import dev.engine_room.flywheel.lib.util.RendererReloadCache;
import dev.engine_room.flywheel.lib.vertex.FullVertexView;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.resources.model.Material;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/** One of the game's models: in one mesh for while nothing moves, which takes one draw, and in its parts. */
record RestingModel(Model whole, ModelTree parts) {
    private static final RendererReloadCache<Key, RestingModel> CACHE = new RendererReloadCache<>(key -> {
        ModelTree parts = ModelTrees.of(key.layer, key.without, key.texture, key.material);
        return new RestingModel(new SingleMeshModel(new SimpleQuadMesh(atRest(parts)), key.material), parts);
    });

    private record Key(ModelLayerLocation layer, Set<String> without, Material texture, GameModelMaterial material) {
    }

    private record Piece(Mesh mesh, Matrix4f pose) {
    }

    /** @param without the paths of parts to leave out, such as {@code /head} */
    static RestingModel of(ModelLayerLocation layer, Set<String> without, Material texture,
                           GameModelMaterial material) {
        return CACHE.get(new Key(layer, without, texture, material));
    }

    /** The vertices of {@code parts}, all quads, where the parts rest. */
    static FullVertexView atRest(ModelTree parts) {
        List<Piece> pieces = new ArrayList<>();
        collect(parts, new Matrix4f(), pieces);
        int vertices = pieces.stream().mapToInt(piece -> piece.mesh.vertexCount()).sum();
        MemoryBlock memory = MemoryBlock.mallocTracked(vertices * FullVertexView.STRIDE);
        int at = 0;
        for (Piece piece : pieces) {
            FullVertexView view = new FullVertexView();
            view.ptr(memory.ptr() + at * FullVertexView.STRIDE);
            view.vertexCount(piece.mesh.vertexCount());
            piece.mesh.write(view);
            place(view, piece.pose);
            at += view.vertexCount();
        }
        FullVertexView whole = new FullVertexView();
        whole.load(memory);
        return whole;
    }

    private static void collect(ModelTree part, Matrix4f around, List<Piece> pieces) {
        PartPose rest = part.initialPose();
        Matrix4f pose = new Matrix4f(around).translate(rest.x / 16, rest.y / 16, rest.z / 16)
                .rotateZYX(rest.zRot, rest.yRot, rest.xRot);
        if (part.model() != null) {
            part.model().meshes().forEach(configured -> pieces.add(new Piece(configured.mesh(), pose)));
        }
        for (int i = 0; i < part.childCount(); i++) collect(part.child(i), pose, pieces);
    }

    private static void place(FullVertexView view, Matrix4f pose) {
        Matrix3f turn = pose.normal(new Matrix3f());
        Vector3f moved = new Vector3f();
        for (int i = 0; i < view.vertexCount(); i++) {
            pose.transformPosition(moved.set(view.x(i), view.y(i), view.z(i)));
            view.x(i, moved.x);
            view.y(i, moved.y);
            view.z(i, moved.z);
            turn.transform(moved.set(view.normalX(i), view.normalY(i), view.normalZ(i))).normalize();
            view.normalX(i, moved.x);
            view.normalY(i, moved.y);
            view.normalZ(i, moved.z);
        }
    }
}
