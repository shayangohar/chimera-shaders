// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.shaderpack.PackEngineDefines;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A pack loads again once each time DLSS or Distant Horizons goes on or off, or a setting its load took changes. */
final class PackReloadTest {
    private int requests;

    @Test
    void aPackThatMatchesDlssStays() {
        PackReload reload = new PackReload();
        assertFalse(reload.check(true, true, this::taken));
        assertFalse(reload.check(false, false, this::taken));
        assertEquals(0, requests);
    }

    @Test
    void eachChangeRequestsOneLoad() {
        PackReload reload = new PackReload();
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
        PackReload reload = new PackReload();
        PackReload.Load all = new PackReload.Load(true, true, true, true, false);
        PackReload.Load noTerrain = new PackReload.Load(true, true, true, false, false);
        PackReload.Load ownTaa = new PackReload.Load(true, false, true, true, false);
        assertFalse(reload.check(all, new PackReload.Load(true, true, true, true, false), this::taken), "equal loads");
        assertTrue(reload.check(noTerrain, all, this::taken), "plants and water off");
        assertFalse(reload.check(noTerrain, all, this::taken), "the load is still queued");
        assertFalse(reload.check(noTerrain, noTerrain, this::taken));
        assertTrue(reload.check(ownTaa, noTerrain, this::taken), "the pack's TAA left alone");
        assertEquals(2, requests);
    }

    /** Only a fresh load changes what a pack sees, so that load is what ends the difference. */
    @Test
    void aPackLoadsAgainOnceDistantHorizonsDraws() {
        PackReload reload = new PackReload();
        try {
            assertFalse(asks(reload, true));
            PackLodInputs.follow(null);
            assertTrue(asks(reload, true), "it draws");
            assertFalse(asks(reload, true), "the load is still queued");
            PackEngineDefines.setDistantHorizons(true);
            assertFalse(asks(reload, true), "the pack loaded for it");
            PackLodInputs.leave();
            assertTrue(asks(reload, true), "it stopped");
            assertFalse(asks(new PackReload(), false), "no pack to load");
        } finally {
            PackLodInputs.leave();
            PackEngineDefines.setDistantHorizons(false);
        }
        assertEquals(2, requests);
    }

    /** What Distant Horizons does each tick loads nothing again, nor does what the first load rightly expected. */
    @Test
    void onlyAChangeOfDistantHorizonsLoadsAgain() {
        PackLodInputs.leave();
        assertTrue(PackLodInputs.follow(null));
        assertFalse(PackLodInputs.follow(null));
        assertTrue(PackLodInputs.leave());
        assertFalse(PackLodInputs.leave());
    }

    private boolean asks(PackReload reload, boolean pack) {
        return reload.check(PackReload.wantsLods(pack), PackEngineDefines.distantHorizons(), this::taken);
    }

    @Test
    void aRequestTheLoaderRefusedIsAskedAgain() {
        PackReload reload = new PackReload();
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
