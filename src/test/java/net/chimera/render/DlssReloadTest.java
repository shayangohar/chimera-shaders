// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A pack loads again once each time DLSS goes on or off. */
final class DlssReloadTest {
    private int requests;

    @Test
    void aPackThatMatchesDlssStays() {
        DlssReload reload = new DlssReload();
        assertFalse(reload.check(true, true, this::taken));
        assertFalse(reload.check(false, false, this::taken));
        assertEquals(0, requests);
    }

    @Test
    void eachChangeRequestsOneLoad() {
        DlssReload reload = new DlssReload();
        assertTrue(reload.check(true, false, this::taken), "DLSS went on");
        assertFalse(reload.check(true, false, this::taken), "the load is still queued");
        assertFalse(reload.check(true, true, this::taken), "the pack loaded for DLSS");
        assertTrue(reload.check(false, true, this::taken), "DLSS went off");
        assertFalse(reload.check(false, true, this::taken));
        assertEquals(2, requests);
    }

    @Test
    void aRequestTheLoaderRefusedIsAskedAgain() {
        DlssReload reload = new DlssReload();
        assertFalse(reload.check(true, false, this::refused), "not ready");
        assertTrue(reload.check(true, false, this::taken), "asked again next frame");
        assertEquals(2, requests);
    }

    private boolean taken() {
        requests++;
        return true;
    }

    private boolean refused() {
        requests++;
        return false;
    }
}
