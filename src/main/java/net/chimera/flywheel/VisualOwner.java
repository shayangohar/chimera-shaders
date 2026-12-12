// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

/** The game's identity of a visual, kept even when the current pack gives two owners the same id. */
record VisualOwner(String entityName, int block) {
    static final VisualOwner NONE = new VisualOwner(null, BakedBlocks.NONE);

    static VisualOwner entity(String name) {
        return new VisualOwner(name, BakedBlocks.NONE);
    }

    static VisualOwner blockEntity(int block) {
        return new VisualOwner(null, block);
    }
}
