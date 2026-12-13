// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.chain;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.chimera.config.ChimeraConfig;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * Which of Create's chain conveyors draw their chains as instances. A conveyor's visual instances them only once
 * Create's renderer is known to ask here, so a renderer this hook missed never draws them a second time.
 */
public final class Chains {
    private static final Set<BlockEntity> INSTANCED = ConcurrentHashMap.newKeySet();
    private static volatile boolean rendererAsks;

    private Chains() {
    }

    /**
     * ChainConveyorRenderer.renderChains, on the render thread: whether to leave {@code conveyor}'s chains to its
     * instances, in the level and shadow passes alike.
     */
    public static boolean instanced(BlockEntity conveyor) {
        rendererAsks = true;
        return INSTANCED.contains(conveyor);
    }

    /** Whether a conveyor's visual should draw its chains now; never under another Flywheel backend. */
    static boolean wanted() {
        ChimeraConfig config = ChimeraConfig.get();
        return rendererAsks && config.flywheelInstancing() && config.flywheelChains() && ChainConveyors.readable();
    }

    static void drawing(BlockEntity conveyor) {
        INSTANCED.add(conveyor);
    }

    static void stopped(BlockEntity conveyor) {
        INSTANCED.remove(conveyor);
    }
}
