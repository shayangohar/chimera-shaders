// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.api.instance.InstanceType;
import dev.engine_room.flywheel.api.model.Model;

/** What one instancer draws, including the visual whose ids the pack reads. */
record InstancerKey<I extends Instance>(Embedding embedding, VisualOwner visual, InstanceType<I> type, Model model,
                                        int bias) {
    /** An entity's visual and every moving structure cast shadows as entities. */
    boolean entity() {
        return embedding != null || visual.entityName() != null;
    }
}
