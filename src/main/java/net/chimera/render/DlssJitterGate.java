// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

/**
 * Whether the world jitters this frame. Only DLSS knows a frame's jitter; a frame it never upscales shows shifted, so
 * once one goes by unupscaled the jitter stops until DLSS upscales a frame again.
 */
final class DlssJitterGate {
    /** Whether DLSS upscaled the frame begun last; so before the first, the jitter starts at once. */
    private boolean upscaled = true;

    /** Begins a world frame: it jitters when it {@code may} and DLSS upscaled the last one. */
    boolean beginFrame(boolean may) {
        boolean last = this.upscaled;
        this.upscaled = false;
        return may && last;
    }

    /** DLSS upscaled the frame begun last. */
    void upscaled() {
        this.upscaled = true;
    }
}
