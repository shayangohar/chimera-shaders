// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class GpuPassStackTest {
    @Test
    void aPassOpensInsideTheInnermostOne() {
        GpuPassStack open = new GpuPassStack();
        assertEquals("frame/world", open.push("world"));
        assertEquals("frame/world/shadow", open.push("shadow"));
        assertEquals("frame/world/shadow", open.current());
    }

    @Test
    void closingAPassClosesThoseStillOpenInsideIt() {
        GpuPassStack open = new GpuPassStack();
        open.push("world");
        open.push("shadow");
        assertTrue(open.pop("world"));
        assertEquals("frame", open.current());
    }

    @Test
    void closingAPassThatIsNotOpenChangesNothing() {
        GpuPassStack open = new GpuPassStack();
        open.push("world");
        assertFalse(open.pop("shadow"));
        assertFalse(open.pop("frame"));
        assertEquals("frame/world", open.current());
    }

    @Test
    void aNameMatchesWholePassesOnly() {
        GpuPassStack open = new GpuPassStack();
        open.push("composite passes");
        open.push("composite");
        assertTrue(open.pop("composite"));
        assertEquals("frame/composite passes", open.current());
        assertFalse(open.pop("passes"));
    }
}
