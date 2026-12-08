// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import java.util.function.BooleanSupplier;

/**
 * Loads the pack again once DLSS goes on or off, so its jitter and TAA overrides match DLSS: one request per change,
 * asked again each frame until the pack loader takes it.
 */
final class DlssReload {
    /** Whether the loader took a request since the loaded pack last matched DLSS. */
    private boolean requested;

    /**
     * Requests a load through {@code request} when DLSS is {@code on} but the pack loaded otherwise and none was
     * taken yet; {@code request} says whether the loader took it. True when this frame's request was taken.
     */
    boolean check(boolean on, boolean loadedForDlss, BooleanSupplier request) {
        if (on == loadedForDlss) {
            this.requested = false;
            return false;
        }
        if (this.requested) return false;
        this.requested = request.getAsBoolean();
        return this.requested;
    }
}
