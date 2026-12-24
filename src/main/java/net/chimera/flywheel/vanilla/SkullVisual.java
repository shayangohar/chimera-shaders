// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.vanilla;

import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import dev.engine_room.flywheel.lib.material.CutoutShaders;
import dev.engine_room.flywheel.lib.material.SimpleMaterial;
import dev.engine_room.flywheel.lib.model.EmptyModel;
import dev.engine_room.flywheel.lib.util.RendererReloadCache;
import java.util.Map;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.blockentity.SkullBlockRenderer;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.AbstractSkullBlock;
import net.minecraft.world.level.block.SkullBlock;
import net.minecraft.world.level.block.WallSkullBlock;
import net.minecraft.world.level.block.entity.SkullBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RotationSegment;
import org.joml.Matrix4f;

/** A mob's head that never moves. The game draws the rest: dragons and piglins move, and players bring a skin. */
public final class SkullVisual extends WholeVisual<SkullBlockEntity> {
    static final Map<SkullBlock.Type, ModelLayerLocation> LAYERS = Map.of(
            SkullBlock.Types.SKELETON, ModelLayers.SKELETON_SKULL,
            SkullBlock.Types.WITHER_SKELETON, ModelLayers.WITHER_SKELETON_SKULL,
            SkullBlock.Types.ZOMBIE, ModelLayers.ZOMBIE_HEAD,
            SkullBlock.Types.CREEPER, ModelLayers.CREEPER_HEAD);
    private static final RendererReloadCache<SkullBlock.Type, Model> MODELS = new RendererReloadCache<>(type ->
            new ModelRecorder().draw(ModelRecorder.bake(LAYERS.get(type)))
                    .model(new GameModelMaterial(SimpleMaterial.builder().cutout(CutoutShaders.ONE_TENTH)
                            .texture(SkullBlockRenderer.SKIN_BY_TYPE.get(type)).mipmap(false)
                            .backfaceCulling(false))));

    public SkullVisual(VisualizationContext context, SkullBlockEntity skull, float partialTick) {
        super(context, skull, partialTick, draws(skull) ? MODELS.get(type(skull)) : EmptyModel.INSTANCE,
                pose(skull.getBlockState()));
    }

    static boolean draws(SkullBlockEntity skull) {
        return LAYERS.containsKey(type(skull));
    }

    private static SkullBlock.Type type(SkullBlockEntity skull) {
        return ((AbstractSkullBlock) skull.getBlockState().getBlock()).getType();
    }

    private static Matrix4f pose(BlockState skull) {
        Matrix4f pose = new Matrix4f();
        int segment;
        if (skull.getBlock() instanceof WallSkullBlock) {
            Direction facing = skull.getValue(WallSkullBlock.FACING);
            pose.translation(0.5F - facing.getStepX() * 0.25F, 0.25F, 0.5F - facing.getStepZ() * 0.25F);
            segment = RotationSegment.convertToSegment(facing.getOpposite());
        } else {
            pose.translation(0.5F, 0, 0.5F);
            segment = skull.getValue(SkullBlock.ROTATION);
        }
        return pose.scale(-1, -1, 1).rotateY(RotationSegment.convertToDegrees(segment) * Mth.DEG_TO_RAD);
    }
}
