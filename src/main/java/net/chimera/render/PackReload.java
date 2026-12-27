// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.config.ObjectMotion;
import net.chimera.shaderpack.DlssPackOverrides;
import net.chimera.shaderpack.ObjectMotionScope;
import net.chimera.shaderpack.PackEngineDefines;
import net.chimera.shaderpack.WorldJitter;
import net.chimera.upscale.Upscaler;

import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * Loads the pack again once what it takes from DLSS or Distant Horizons changes, so its jitter, TAA changes, object
 * motion and LODs match them and the player's settings: one request per change, asked again each frame until the pack
 * loader takes it.
 */
final class PackReload {
    /** Whether the loader took a request since the loaded pack last matched. */
    private boolean requested;

    /**
     * What a pack load takes from DLSS, the jitter, the changes to its TAA and what writes its own motion, and whether
     * it sees Distant Horizons.
     */
    record Load(boolean jitter, boolean packTaa, boolean entityMotion, boolean terrainMotion, boolean lods) {
        /** What a pack loaded now would take; {@code pack} is whether one is loaded. */
        static Load wanted(boolean pack) {
            ObjectMotion motion = Upscaler.objectMotion();
            return new Load(Upscaler.on(), Upscaler.changesPackTaa(), motion.entities(), motion.terrain(),
                    wantsLods(pack));
        }

        /** What the loaded pack took. */
        static Load loaded() {
            return new Load(WorldJitter.enabled(), DlssPackOverrides.enabled(), ObjectMotionScope.entities(),
                    ObjectMotionScope.terrain(), PackEngineDefines.distantHorizons());
        }
    }

    /** Whether the loaded pack should see Distant Horizons; without one there is nothing to load for its sake. */
    static boolean wantsLods(boolean pack) {
        return pack ? PackLodInputs.followed() : PackEngineDefines.distantHorizons();
    }

    /**
     * Requests a load through {@code request} when the pack loaded otherwise than {@code wanted} and none was taken
     * yet; {@code request} says whether the loader took it. True when this frame's request was taken.
     */
    <T> boolean check(T wanted, T loaded, BooleanSupplier request) {
        if (Objects.equals(wanted, loaded)) {
            this.requested = false;
            return false;
        }
        if (this.requested) return false;
        this.requested = request.getAsBoolean();
        return this.requested;
    }
}
