// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Vanillin's ChestVisual, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

package net.chimera.flywheel.vanilla;

import dev.engine_room.flywheel.api.visual.SectionTrackedVisual;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import dev.engine_room.flywheel.lib.material.CutoutShaders;
import dev.engine_room.flywheel.lib.material.SimpleMaterial;
import dev.engine_room.flywheel.lib.model.part.InstanceTree;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.time.LocalDate;
import java.time.Month;
import java.util.Set;
import net.chimera.sable.SableMod;
import net.chimera.sable.ShipSky;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.LidBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import org.joml.Matrix4f;

/** A chest of any kind. The halves of a double one open together and share the brighter half's light. */
public final class ChestVisual<T extends BlockEntity & LidBlockEntity> extends RestingVisual<T> {
    private static final GameModelMaterial MATERIAL = new GameModelMaterial(SimpleMaterial.builder()
            .cutout(CutoutShaders.ONE_TENTH).texture(Sheets.CHEST_SHEET).mipmap(false));
    /** The parts vanilla's renderer draws. */
    static final Set<String> PARTS = Set.of("bottom", "lid", "lock");
    private static final boolean SHIPS = SableMod.supported();
    /** Where the other half of a double chest is; null for any other. */
    private final BlockPos otherPos;
    private ChestBlockEntity other;

    public ChestVisual(VisualizationContext context, T chest, float partialTick) {
        super(context, chest, partialTick, model(chest), pose(chest.getBlockState()));
        otherPos = type(blockState) == ChestType.SINGLE ? null
                : pos.relative(ChestBlock.getConnectedDirection(blockState));
    }

    static ModelLayerLocation layer(ChestType type) {
        return switch (type) {
            case SINGLE -> ModelLayers.CHEST;
            case LEFT -> ModelLayers.DOUBLE_CHEST_LEFT;
            case RIGHT -> ModelLayers.DOUBLE_CHEST_RIGHT;
        };
    }

    private static RestingModel model(BlockEntity chest) {
        ChestType type = type(chest.getBlockState());
        LocalDate today = LocalDate.now();
        boolean christmas = today.getMonth() == Month.DECEMBER && today.getDayOfMonth() >= 24
                && today.getDayOfMonth() <= 26;
        return RestingModel.of(layer(type), Set.of(), Sheets.chooseMaterial(chest, type, christmas), MATERIAL);
    }

    private static ChestType type(BlockState chest) {
        return chest.getOptionalValue(ChestBlock.TYPE).orElse(ChestType.SINGLE);
    }

    private static Matrix4f pose(BlockState chest) {
        return new Matrix4f().translation(0.5F, 0.5F, 0.5F)
                .rotateY(-chest.getValue(ChestBlock.FACING).toYRot() * Mth.DEG_TO_RAD).translate(-0.5F, -0.5F, -0.5F);
    }

    /** The other half, which may load after this one. */
    private ChestBlockEntity other() {
        if (otherPos == null || other != null && !other.isRemoved()) return other;
        BlockState beside = level.getBlockState(otherPos);
        other = beside.is(blockState.getBlock()) && type(beside) == type(blockState).getOpposite()
                && beside.getValue(ChestBlock.FACING) == blockState.getValue(ChestBlock.FACING)
                && level.getBlockEntity(otherPos) instanceof ChestBlockEntity half ? half : null;
        // on a contraption, which sets no sections, Flywheel's shader lights it
        if (other != null && lightSections != null) updateLight(0);
        return other;
    }

    @Override
    protected float moved(float partialTick) {
        ChestBlockEntity half = other();
        float open = blockEntity.getOpenNess(partialTick);
        return half == null ? open : Math.max(open, half.getOpenNess(partialTick));
    }

    @Override
    protected void move(InstanceTree parts, float open) {
        float shut = 1 - open;
        float angle = -(1 - shut * shut * shut) * Mth.HALF_PI;
        parts.childOrThrow("lid").xRot(angle);
        parts.childOrThrow("lock").xRot(angle);
    }

    @Override
    protected int light() {
        int own = computePackedLight();
        if (other == null) return own;
        int others = LevelRenderer.getLightColor(level, otherPos);
        if (SHIPS) others = ShipSky.reaching(otherPos, others);
        return LightTexture.pack(Math.max(LightTexture.block(own), LightTexture.block(others)),
                Math.max(LightTexture.sky(own), LightTexture.sky(others)));
    }

    @Override
    public void setSectionCollector(SectionTrackedVisual.SectionCollector collector) {
        lightSections = collector;
        long own = SectionPos.asLong(pos);
        long others = otherPos == null ? own : SectionPos.asLong(otherPos);
        collector.sections(own == others ? LongSet.of(own) : LongSet.of(own, others));
    }
}
