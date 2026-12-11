// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import net.chimera.render.LightEmission;
import net.chimera.render.shader.ChimeraTerrainPipelines;
import net.minecraft.world.level.block.Block;

/**
 * What a shader pack knows a block by, for the vertices baked from it ({@link BakedBlocks}); a block is the game's
 * number for its state.
 */
interface BlockIds {
    /** The block's block.properties id (mc_Entity), -1 when the pack names it nowhere. */
    int id(int block);

    /** The light the block gives off, at_midBlock's fourth byte. */
    int emission(int block);

    /** Another object once the ids change. */
    Object version();

    /** The loaded pack's, as its terrain has them. */
    BlockIds PACK = new BlockIds() {
        @Override
        public int id(int block) {
            return ChimeraTerrainPipelines.blockStateId(Block.stateById(block));
        }

        @Override
        public int emission(int block) {
            return LightEmission.of(Block.stateById(block));
        }

        @Override
        public Object version() {
            return ChimeraTerrainPipelines.blockIds();
        }
    };
}
