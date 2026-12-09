// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A pack loads again once each time DLSS goes on or off, or a setting its load took changes. */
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

    /** Object motion or the pack's TAA changes turned off while DLSS stays on loads the pack again, once. */
    @Test
    void aSettingTheLoadTookRequestsOneLoad() {
        DlssReload reload = new DlssReload();
        DlssReload.Load all = new DlssReload.Load(true, true, true, true);
        DlssReload.Load noTerrain = new DlssReload.Load(true, true, true, false);
        DlssReload.Load ownTaa = new DlssReload.Load(true, false, true, true);
        assertFalse(reload.check(all, new DlssReload.Load(true, true, true, true), this::taken), "equal loads");
        assertTrue(reload.check(noTerrain, all, this::taken), "plants and water off");
        assertFalse(reload.check(noTerrain, all, this::taken), "the load is still queued");
        assertFalse(reload.check(noTerrain, noTerrain, this::taken));
        assertTrue(reload.check(ownTaa, noTerrain, this::taken), "the pack's TAA left alone");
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
