// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Vanillin's ShulkerBoxVisual, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

package net.chimera.flywheel.vanilla;

import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import dev.engine_room.flywheel.lib.material.CutoutShaders;
import dev.engine_room.flywheel.lib.material.SimpleMaterial;
import dev.engine_room.flywheel.lib.model.part.InstanceTree;
import java.util.Set;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.resources.model.Material;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Matrix4f;

/** A shulker box, drawn with the mob's model less its head. */
public final class ShulkerBoxVisual extends RestingVisual<ShulkerBoxBlockEntity> {
    private static final GameModelMaterial MATERIAL = new GameModelMaterial(SimpleMaterial.builder()
            .cutout(CutoutShaders.ONE_TENTH).texture(Sheets.SHULKER_SHEET).mipmap(false).backfaceCulling(false));
    /** The parts vanilla's renderer draws. */
    static final Set<String> PARTS = Set.of("base", "lid");

    public ShulkerBoxVisual(VisualizationContext context, ShulkerBoxBlockEntity box, float partialTick) {
        super(context, box, partialTick, RestingModel.of(ModelLayers.SHULKER, Set.of("/head"), texture(box), MATERIAL),
                pose(box.getBlockState()));
    }

    private static Material texture(ShulkerBoxBlockEntity box) {
        DyeColor colour = box.getColor();
        return colour == null ? Sheets.DEFAULT_SHULKER_TEXTURE_LOCATION
                : Sheets.SHULKER_TEXTURE_LOCATION.get(colour.getId());
    }

    private static Matrix4f pose(BlockState box) {
        Direction facing = box.getOptionalValue(ShulkerBoxBlock.FACING).orElse(Direction.UP);
        return new Matrix4f().translation(0.5F, 0.5F, 0.5F).scale(0.9995F).rotate(facing.getRotation())
                .scale(1, -1, -1).translate(0, -1, 0);
    }

    @Override
    protected float moved(float partialTick) {
        return blockEntity.getProgress(partialTick);
    }

    @Override
    protected void move(InstanceTree parts, float open) {
        InstanceTree lid = parts.childOrThrow("lid");
        lid.yPos(24 - open * 8);
        lid.yRot(270 * open * Mth.DEG_TO_RAD);
    }
}
