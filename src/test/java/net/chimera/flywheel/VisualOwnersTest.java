// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Owners resolve once, and only a changed id for an owner in use asks for the visuals again. */
final class VisualOwnersTest {
    private final Fixtures.Ids ids = new Fixtures.Ids();
    private final VisualOwners owners = new VisualOwners(ids, () -> ids.entities);

    @Test
    void ownersResolveToThePacksIds(@TempDir Path shaders) throws IOException {
        assertEquals(new VisualOwner(false, 42), owners.blockEntity(7));
        assertEquals(new VisualOwner(false, 0xFFFF), owners.blockEntity(8), "a block the pack names nowhere");
        assertEquals(new VisualOwner(true, 0), owners.entity("create:package"), "no entity map");
        ids.readEntities(shaders, "entity.53000=create:package\n");
        assertEquals(new VisualOwner(true, 0xFFFF), owners.entity("create:train"), "a name the map leaves out");
        assertSame(owners.blockEntity(7), owners.blockEntity(7));
    }

    @Test
    void aMapWithTheSameIdsForOwnersInUseChangesNothing(@TempDir Path shaders) throws IOException {
        ids.readEntities(shaders, "entity.53000=create:package\n");
        owners.blockEntity(7);
        owners.entity("create:package");
        assertFalse(owners.changed());
        ids.version = new Object();
        ids.readEntities(shaders, "entity.53000=create:package\nentity.53001=create:train\n");
        assertFalse(owners.changed(), "the train has no visual yet");
        ids.blockId = 60000;
        assertFalse(owners.changed(), "only a new map object is looked at");
    }

    @Test
    void aChangedIdForAnOwnerInUseResolvesItAfresh(@TempDir Path shaders) throws IOException {
        owners.entity("create:package");
        ids.readEntities(shaders, "entity.53000=create:package\n");
        assertTrue(owners.changed());
        assertFalse(owners.changed());
        assertEquals(new VisualOwner(true, 53000), owners.entity("create:package"));

        owners.blockEntity(7);
        ids.blockId = 60000;
        ids.version = new Object();
        assertTrue(owners.changed());
        assertEquals(new VisualOwner(false, 60000), owners.blockEntity(7));
    }
}
