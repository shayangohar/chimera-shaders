// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.vanilla;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.lib.memory.MemoryBlock;
import dev.engine_room.flywheel.lib.model.SimpleQuadMesh;
import dev.engine_room.flywheel.lib.model.SingleMeshModel;
import dev.engine_room.flywheel.lib.vertex.PosTexNormalVertexView;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.resources.model.Material;

/** Records what the game's own model code draws, as one mesh. */
final class ModelRecorder implements VertexConsumer {
    /** Position, texture and normal. */
    private static final int FLOATS = 8;
    private final FloatArrayList recorded = new FloatArrayList();

    /** A new copy of the layer's model, which any thread may pose. */
    static ModelPart bake(ModelLayerLocation layer) {
        return Minecraft.getInstance().getEntityModels().bakeLayer(layer);
    }

    /** Records {@code part} as it is posed, with the texture its sheet holds as {@code texture}. */
    ModelRecorder draw(ModelPart part, Material texture) {
        return draw(part, texture.sprite().wrap(this));
    }

    /** Records {@code part} with a texture of its own. */
    ModelRecorder draw(ModelPart part) {
        return draw(part, this);
    }

    private ModelRecorder draw(ModelPart part, VertexConsumer into) {
        part.render(new PoseStack(), into, 0, 0);
        return this;
    }

    Model model(GameModelMaterial material) {
        return new SingleMeshModel(new SimpleQuadMesh(vertices()), material);
    }

    PosTexNormalVertexView vertices() {
        int count = recorded.size() / FLOATS;
        PosTexNormalVertexView view = new PosTexNormalVertexView();
        view.load(MemoryBlock.mallocTracked(count * PosTexNormalVertexView.STRIDE));
        for (int i = 0; i < count; i++) {
            int at = i * FLOATS;
            view.x(i, recorded.getFloat(at));
            view.y(i, recorded.getFloat(at + 1));
            view.z(i, recorded.getFloat(at + 2));
            view.u(i, recorded.getFloat(at + 3));
            view.v(i, recorded.getFloat(at + 4));
            view.normalX(i, recorded.getFloat(at + 5));
            view.normalY(i, recorded.getFloat(at + 6));
            view.normalZ(i, recorded.getFloat(at + 7));
        }
        return view;
    }

    @Override
    public VertexConsumer addVertex(float x, float y, float z) {
        recorded.addElements(recorded.size(), new float[] {x, y, z, 0, 0, 0, 0, 0});
        return this;
    }

    @Override
    public VertexConsumer setUv(float u, float v) {
        recorded.set(recorded.size() - 5, u);
        recorded.set(recorded.size() - 4, v);
        return this;
    }

    @Override
    public VertexConsumer setNormal(float x, float y, float z) {
        recorded.set(recorded.size() - 3, x);
        recorded.set(recorded.size() - 2, y);
        recorded.set(recorded.size() - 1, z);
        return this;
    }

    // the instance brings its own colour, overlay and light

    @Override
    public VertexConsumer setColor(int red, int green, int blue, int alpha) {
        return this;
    }

    @Override
    public VertexConsumer setUv1(int u, int v) {
        return this;
    }

    @Override
    public VertexConsumer setUv2(int u, int v) {
        return this;
    }
}
