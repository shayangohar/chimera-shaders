// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.vanilla;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.lib.memory.MemoryBlock;
import dev.engine_room.flywheel.lib.model.EmptyModel;
import dev.engine_room.flywheel.lib.model.SimpleQuadMesh;
import dev.engine_room.flywheel.lib.model.SingleMeshModel;
import dev.engine_room.flywheel.lib.vertex.FullVertexView;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.Material;
import net.minecraft.core.Vec3i;
import net.minecraft.util.FastColor;
import org.joml.Vector3f;

/** Records what the game's own model code draws, as one mesh. */
final class ModelRecorder implements VertexConsumer {
    /** Position, texture and normal. */
    private static final int FLOATS = 8;
    /** The ints of a baked quad's vertex. */
    private static final int QUAD_INTS = 8;
    private final FloatArrayList recorded = new FloatArrayList();
    /** One a vertex, ARGB. */
    private final IntArrayList colours = new IntArrayList();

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
        return colours.isEmpty() ? EmptyModel.INSTANCE
                : new SingleMeshModel(new SimpleQuadMesh(vertices()), material);
    }

    FullVertexView vertices() {
        int count = colours.size();
        FullVertexView view = new FullVertexView();
        view.load(MemoryBlock.mallocTracked(count * FullVertexView.STRIDE));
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
            int colour = colours.getInt(i);
            view.r(i, FastColor.ARGB32.red(colour) / 255F);
            view.g(i, FastColor.ARGB32.green(colour) / 255F);
            view.b(i, FastColor.ARGB32.blue(colour) / 255F);
            view.a(i, FastColor.ARGB32.alpha(colour) / 255F);
            // the instance brings these
            view.overlay(i, OverlayTexture.NO_OVERLAY);
            view.light(i, 0);
        }
        return view;
    }

    @Override
    public VertexConsumer addVertex(float x, float y, float z) {
        recorded.addElements(recorded.size(), new float[] {x, y, z, 0, 0, 0, 0, 0});
        colours.add(-1);
        return this;
    }

    @Override
    public VertexConsumer setColor(int red, int green, int blue, int alpha) {
        colours.set(colours.size() - 1, FastColor.ARGB32.color(alpha, red, green, blue));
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

    @Override
    public VertexConsumer setUv1(int u, int v) {
        return this;
    }

    @Override
    public VertexConsumer setUv2(int u, int v) {
        return this;
    }

    /** The interface's own passes its colour as VulkanMod's formats store it, red and blue the other way round. */
    @Override
    public void putBulkData(PoseStack.Pose pose, BakedQuad quad, float[] brightness, float red, float green,
                            float blue, float alpha, int[] lights, int overlay, boolean quadColour) {
        int[] corners = quad.getVertices();
        Vec3i face = quad.getDirection().getNormal();
        Vector3f normal = pose.normal().transform(new Vector3f(face.getX(), face.getY(), face.getZ()));
        Vector3f at = new Vector3f();
        for (int i = 0; i < corners.length / QUAD_INTS; i++) {
            int from = i * QUAD_INTS;
            pose.pose().transformPosition(Float.intBitsToFloat(corners[from]), Float.intBitsToFloat(corners[from + 1]),
                    Float.intBitsToFloat(corners[from + 2]), at);
            // red in the low byte
            int own = quadColour ? corners[from + 3] : -1;
            float lit = brightness[i] / 255F;
            addVertex(at.x, at.y, at.z)
                    .setColor((own & 0xFF) * lit * red, (own >> 8 & 0xFF) * lit * green,
                            (own >> 16 & 0xFF) * lit * blue, (own >>> 24) / 255F * alpha)
                    .setUv(Float.intBitsToFloat(corners[from + 4]), Float.intBitsToFloat(corners[from + 5]))
                    .setNormal(normal.x, normal.y, normal.z);
        }
    }
}
