// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.vanilla;

import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import dev.engine_room.flywheel.lib.material.SimpleMaterial;
import dev.engine_room.flywheel.lib.model.EmptyModel;
import dev.engine_room.flywheel.lib.util.RendererReloadCache;
import net.minecraft.client.model.BookModel;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.blockentity.EnchantTableRenderer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.entity.LecternBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Matrix4f;

/** The open book on a lectern, if it has one. */
public final class LecternVisual extends WholeVisual<LecternBlockEntity> {
    private static final GameModelMaterial MATERIAL =
            new GameModelMaterial(SimpleMaterial.builder().mipmap(false));
    private static final RendererReloadCache<ModelLayerLocation, Model> MODELS = new RendererReloadCache<>(layer -> {
        ModelPart book = ModelRecorder.bake(layer);
        // as vanilla's renderer opens it
        new BookModel(book).setupAnim(0, 0.1F, 0.9F, 1.2F);
        return new ModelRecorder().draw(book, EnchantTableRenderer.BOOK_LOCATION).model(MATERIAL);
    });

    public LecternVisual(VisualizationContext context, LecternBlockEntity lectern, float partialTick) {
        super(context, lectern, partialTick, lectern.getBlockState().getValue(LecternBlock.HAS_BOOK)
                ? MODELS.get(ModelLayers.BOOK) : EmptyModel.INSTANCE, pose(lectern.getBlockState()));
    }

    private static Matrix4f pose(BlockState lectern) {
        return new Matrix4f().translation(0.5F, 1.0625F, 0.5F)
                .rotateY(-lectern.getValue(LecternBlock.FACING).getClockWise().toYRot() * Mth.DEG_TO_RAD)
                .rotateZ(67.5F * Mth.DEG_TO_RAD).translate(0, -0.125F, 0);
    }
}
