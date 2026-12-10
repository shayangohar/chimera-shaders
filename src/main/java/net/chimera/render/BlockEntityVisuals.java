// SPDX-License-Identifier: LGPL-3.0-only
package net.chimera.render;

import java.util.function.Predicate;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * Block entities an instancing library draws in place of their renderers. VulkanMod compiles sections without
 * vanilla's SectionCompiler, where Flywheel claims them, so its chunk builder asks here instead.
 */
public final class BlockEntityVisuals {
    private static volatile Predicate<BlockEntity> claim = blockEntity -> false;

    private BlockEntityVisuals() {}

    /** {@code next} takes a block entity's drawing over, true when its renderer must then draw nothing. */
    public static void claimWith(Predicate<BlockEntity> next) {
        claim = next;
    }

    /** Called on chunk builder threads as a section is compiled. */
    public static boolean claim(BlockEntity blockEntity) {
        return claim.test(blockEntity);
    }
}
