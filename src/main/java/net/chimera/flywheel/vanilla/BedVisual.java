// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.vanilla;

import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.api.visual.SectionTrackedVisual;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import dev.engine_room.flywheel.lib.material.SimpleMaterial;
import dev.engine_room.flywheel.lib.util.RendererReloadCache;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.entity.BedBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import org.joml.Matrix4f;

/** Half a bed, which shares the brighter half's light. */
public final class BedVisual extends WholeVisual<BedBlockEntity> {
    private static final GameModelMaterial MATERIAL =
            new GameModelMaterial(SimpleMaterial.builder().texture(Sheets.BED_SHEET).mipmap(false));
    private static final RendererReloadCache<Half, Model> MODELS = new RendererReloadCache<>(half ->
            new ModelRecorder().draw(ModelRecorder.bake(half.part == BedPart.HEAD ? ModelLayers.BED_HEAD
                    : ModelLayers.BED_FOOT), Sheets.BED_TEXTURES[half.colour.getId()]).model(MATERIAL));
    private final BlockPos otherPos;

    private record Half(BedPart part, DyeColor colour) {
    }

    public BedVisual(VisualizationContext context, BedBlockEntity bed, float partialTick) {
        super(context, bed, partialTick,
                MODELS.get(new Half(bed.getBlockState().getValue(BedBlock.PART), bed.getColor())),
                pose(bed.getBlockState()));
        otherPos = pos.relative(BedBlock.getConnectedDirection(blockState));
    }

    private static Matrix4f pose(BlockState bed) {
        return new Matrix4f().translation(0, 0.5625F, 0).rotateX(Mth.HALF_PI).translate(0.5F, 0.5F, 0.5F)
                .rotateZ((180 + bed.getValue(BedBlock.FACING).toYRot()) * Mth.DEG_TO_RAD)
                .translate(-0.5F, -0.5F, -0.5F);
    }

    @Override
    protected int light() {
        BlockState beside = level.getBlockState(otherPos);
        return beside.is(blockState.getBlock()) && beside.getValue(BedBlock.PART) != blockState.getValue(BedBlock.PART)
                && beside.getValue(BedBlock.FACING) == blockState.getValue(BedBlock.FACING)
                ? lightWith(otherPos) : computePackedLight();
    }

    @Override
    public void setSectionCollector(SectionTrackedVisual.SectionCollector collector) {
        trackWith(collector, otherPos);
    }
}
