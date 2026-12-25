// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.vanilla;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import dev.engine_room.flywheel.lib.instance.TransformedInstance;
import dev.engine_room.flywheel.lib.material.SimpleMaterial;
import dev.engine_room.flywheel.lib.util.RendererReloadCache;
import java.lang.ref.WeakReference;
import net.chimera.flywheel.vanilla.GameModelMaterial.Program;
import net.chimera.mixin.ChimeraPaintingRendererInvoker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.PaintingTextureManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.decoration.Painting;
import net.minecraft.world.entity.decoration.PaintingVariant;
import org.joml.Matrix4f;

/** A painting lit alike all over. The game lights each block of one by itself, so it draws the rest. */
public final class PaintingVisual extends GameEntityVisual<Painting> {
    private static final RendererReloadCache<Shape, Model> MODELS = new RendererReloadCache<>(PaintingVisual::bake);
    private PaintingVariant variant;
    private TransformedInstance instance;
    private float yaw;
    private int light = -1;

    /** @param painting one of the variant, whose place and light the mesh leaves out; weak, as the cache keeps it */
    private record Shape(PaintingVariant variant, WeakReference<Painting> painting) {
        @Override
        public boolean equals(Object other) {
            return other instanceof Shape shape && shape.variant.equals(variant);
        }

        @Override
        public int hashCode() {
            return variant.hashCode();
        }
    }

    public PaintingVisual(VisualizationContext context, Painting painting, float partialTick) {
        super(context, painting, partialTick);
        start(partialTick);
    }

    private static Model bake(Shape shape) {
        Minecraft game = Minecraft.getInstance();
        PaintingTextureManager textures = game.getPaintingTextures();
        TextureAtlasSprite back = textures.getBackSprite();
        ModelRecorder recorder = new ModelRecorder();
        Painting painting = shape.painting.get();
        ((ChimeraPaintingRendererInvoker) game.getEntityRenderDispatcher().getRenderer(painting))
                .chimera$renderPainting(new PoseStack(), recorder, painting, shape.variant.width(),
                        shape.variant.height(), textures.get(shape.variant), back);
        return recorder.model(new GameModelMaterial(SimpleMaterial.builder().texture(back.atlasLocation())
                .mipmap(false), Program.ENTITY, null));
    }

    @Override
    protected boolean update() {
        PaintingVariant now = entity.getVariant().value();
        int lit = evenLight(now.width(), now.height());
        if (lit == -1) return false;
        if (!now.equals(variant)) {
            variant = now;
            if (instance != null) instance.delete();
            Model model = MODELS.get(new Shape(now, new WeakReference<>(entity)));
            drawsWith(model);
            instance = instance(model);
            instance.setVisible(shown());
            light = -1;
        }
        if (lit != light || yaw != entity.getYRot()) {
            light = lit;
            yaw = entity.getYRot();
            instance.light(lit).setChanged();
            moved();
        }
        return true;
    }

    /** The light PaintingRenderer finds for every block of the painting, or -1 where they differ. */
    private int evenLight(int width, int height) {
        Direction side = entity.getDirection();
        // along the wall, as the renderer goes
        int along = side == Direction.NORTH || side == Direction.EAST ? 1 : -1;
        boolean alongX = side.getAxis() == Direction.Axis.Z;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int even = -1;
        for (int i = 0; i < width; i++) {
            double across = along * (i + 0.5 - width / 2.0);
            for (int j = 0; j < height; j++) {
                pos.set(alongX ? Mth.floor(entity.getX() + across) : entity.getBlockX(),
                        Mth.floor(entity.getY() + j + 0.5 - height / 2.0),
                        alongX ? entity.getBlockZ() : Mth.floor(entity.getZ() + across));
                int here = LevelRenderer.getLightColor(level, pos);
                if (even != -1 && here != even) return -1;
                even = here;
            }
        }
        return even;
    }

    @Override
    protected void show(boolean shown) {
        if (instance != null) instance.setVisible(shown);
    }

    @Override
    protected void place(Matrix4f place, float partialTick) {
        instance.setTransform(place.rotateY((180 - yaw) * Mth.DEG_TO_RAD)).setChanged();
    }

    @Override
    protected void _delete() {
        super._delete();
        if (instance != null) instance.delete();
    }
}
