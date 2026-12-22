// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

/**
 * What the pack knows a visual's owner by: an entity or a block entity, and the unsigned 16-bit id FamilyVertexWriter
 * writes for it. Owners the pack gives the same id share instancers.
 */
record VisualOwner(boolean entity, int id) {
    static final VisualOwner NONE = new VisualOwner(false, 0);

    /** entityId as Colorwheel gives it: -1 for what is no entity, or one the pack does not list. */
    int entityId() {
        return entity ? listed() : -1;
    }

    /** blockEntityId as Colorwheel gives it, -1 likewise. */
    int blockEntityId() {
        return entity || equals(NONE) ? -1 : listed();
    }

    private int listed() {
        return id == 0xFFFF ? -1 : id;
    }
}
