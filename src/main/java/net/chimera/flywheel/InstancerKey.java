// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.api.instance.InstanceType;
import dev.engine_room.flywheel.api.model.Model;

/**
 * What one instancer draws: a model, with one instance type, in one place, at one draw order. {@code entity} says an
 * entity owns the instances: an entity's visual made them, or they move with a structure, which is an entity's.
 */
record InstancerKey<I extends Instance>(Embedding embedding, boolean entity, InstanceType<I> type, Model model,
                                        int bias) {
}
