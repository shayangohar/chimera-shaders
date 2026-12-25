// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.config.ObjectMotion;
import net.chimera.shaderpack.DlssPackOverrides;
import net.chimera.shaderpack.ObjectMotionScope;
import net.chimera.shaderpack.WorldJitter;
import net.chimera.upscale.Upscaler;

import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * Loads the pack again once what it takes from DLSS changes, so its jitter, TAA changes and object motion match DLSS
 * and the player's settings: one request per change, asked again each frame until the pack loader takes it.
 */
final class DlssReload {
    /** Whether the loader took a request since the loaded pack last matched. */
    private boolean requested;

    /** What a pack load takes from DLSS: the jitter, the changes to its TAA, and what writes its own motion. */
    record Load(boolean jitter, boolean packTaa, boolean entityMotion, boolean terrainMotion) {
        /** What a pack loaded now would take. */
        static Load wanted() {
            ObjectMotion motion = Upscaler.objectMotion();
            return new Load(Upscaler.on(), Upscaler.changesPackTaa(), motion.entities(), motion.terrain());
        }

        /** What the loaded pack took. */
        static Load loaded() {
            return new Load(WorldJitter.enabled(), DlssPackOverrides.enabled(), ObjectMotionScope.entities(),
                    ObjectMotionScope.terrain());
        }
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
