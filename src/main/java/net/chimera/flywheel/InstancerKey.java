// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.api.instance.InstanceType;
import dev.engine_room.flywheel.api.model.Model;

/** What one instancer draws; {@code entity} when an entity's visual made the instances or a structure moves them. */
record InstancerKey<I extends Instance>(Embedding embedding, boolean entity, InstanceType<I> type, Model model,
                                        int bias) {
}
