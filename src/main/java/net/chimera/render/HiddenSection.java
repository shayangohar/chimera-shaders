// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

/** A chunk section, through ChimeraRenderSectionMixin: when {@link HiddenTest} last saw it. */
public interface HiddenSection {
    /** As {@link HiddenHistory} numbers frames, or 0 for never. */
    int chimera$lastSeen();

    void chimera$setLastSeen(int frame);
}
