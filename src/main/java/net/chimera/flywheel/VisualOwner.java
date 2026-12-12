// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

/**
 * What the pack knows a visual's owner by: an entity or a block entity, and the unsigned 16-bit id FamilyVertexWriter
 * writes for it. Owners the pack gives the same id share instancers.
 */
record VisualOwner(boolean entity, int id) {
    static final VisualOwner NONE = new VisualOwner(false, 0);
}
