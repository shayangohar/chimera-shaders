// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.chimera.sable.Ships;
import net.vulkanmod.render.chunk.build.task.BuildTask;
import net.vulkanmod.render.chunk.build.task.SortTransparencyTask;
import net.vulkanmod.render.vertex.TerrainBufferBuilder;
import org.joml.Vector3fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Sorts a ship's see-through faces for the camera as the ship sees it, which VulkanMod's world position is not. */
@Mixin(value = {BuildTask.class, SortTransparencyTask.class}, remap = false)
public abstract class ShipSortMixin {
    @WrapOperation(method = {"compile", "runTask"}, at = @At(value = "INVOKE",
            target = "Lnet/vulkanmod/render/vertex/TerrainBufferBuilder;setupQuadSorting(FFF)V"))
    private void chimera$sortOnShip(TerrainBufferBuilder builder, float x, float y, float z,
                                    Operation<Void> original) {
        Vector3fc camera = Ships.camera(((ShipTaskAccessor) this).chimera$section());
        if (camera == null) original.call(builder, x, y, z);
        else original.call(builder, camera.x(), camera.y(), camera.z());
    }
}
