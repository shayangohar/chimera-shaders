// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Vanillin's BellVisual, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

package net.chimera.flywheel.vanilla;

import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import dev.engine_room.flywheel.lib.material.SimpleMaterial;
import dev.engine_room.flywheel.lib.model.part.InstanceTree;
import java.util.Set;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.blockentity.BellRenderer;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import org.joml.Matrix4f;

/** The body of a bell; its frame is part of the terrain. */
public final class BellVisual extends RestingVisual<BellBlockEntity> {
    private static final GameModelMaterial MATERIAL =
            new GameModelMaterial(SimpleMaterial.builder().mipmap(false));
    /** The part vanilla's renderer swings. */
    static final Set<String> PARTS = Set.of("bell_body");

    public BellVisual(VisualizationContext context, BellBlockEntity bell, float partialTick) {
        super(context, bell, partialTick,
                RestingModel.of(ModelLayers.BELL, Set.of(), BellRenderer.BELL_RESOURCE_LOCATION, MATERIAL),
                new Matrix4f());
    }

    @Override
    protected float moved(float partialTick) {
        if (!blockEntity.shaking) return 0;
        float time = blockEntity.ticks + partialTick;
        return Mth.sin(time / Mth.PI) / (4 + time / 3);
    }

    @Override
    protected void move(InstanceTree parts, float swing) {
        Direction from = blockEntity.clickDirection;
        InstanceTree body = parts.childOrThrow("bell_body");
        body.xRot(from == Direction.NORTH ? -swing : from == Direction.SOUTH ? swing : 0);
        body.zRot(from == Direction.EAST ? -swing : from == Direction.WEST ? swing : 0);
    }
}
