// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.mixin;

import dev.engine_room.flywheel.api.visual.TickableVisual;
import dev.engine_room.flywheel.api.visualization.VisualEmbedding;
import dev.engine_room.flywheel.lib.visual.AbstractBlockEntityVisual;
import net.chimera.flywheel.chain.ChainSet;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Create's chain conveyor visual, which draws the wheel and guards, also draws the chains (ChainSet). */
@Pseudo
@Mixin(targets = "com.simibubi.create.content.kinetics.chainConveyor.ChainConveyorVisual")
abstract class ChainConveyorVisualMixin extends AbstractBlockEntityVisual<BlockEntity> {
    @Unique
    private final ChainSet chimera$chains = new ChainSet();

    private ChainConveyorVisualMixin() {
        super(null, null, 0);
    }

    @Inject(method = "tick", at = @At("TAIL"))
    private void chimera$tickChains(TickableVisual.Context context, CallbackInfo callback) {
        chimera$chains.tick(blockEntity, getVisualPosition(), instancerProvider(),
                visualizationContext instanceof VisualEmbedding);
    }

    @Inject(method = "_delete", at = @At("TAIL"))
    private void chimera$deleteChains(CallbackInfo callback) {
        chimera$chains.delete(blockEntity);
    }
}
