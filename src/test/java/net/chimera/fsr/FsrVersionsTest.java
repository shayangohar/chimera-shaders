// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What AMD's library offers on a real GPU, and that what it runs is what Chimera picked. */
final class FsrVersionsTest {
    @Test
    void theLibraryRunsWhatChimeraPicks() {
        try (FsrTestDevice device = new FsrTestDevice("fsr-versions")) {
            List<FsrApi.Version> versions = device.api.versions();
            System.out.println("[chimera] FSR offers " + versions + "; device: " + Fsr4Device.describe()
                    + "; no FSR 4: " + Fsr.fsr4Block(versions, Fsr4Device.state(), Fsr4Device.missing()));
            for (FsrVersion wanted : FsrVersion.values()) {
                FsrApi.Version picked = Fsr.choose(versions, wanted, Fsr4Device.missing().isEmpty());
                assertTrue(picked.major() == 3 || picked.major() == 4, versions::toString);
                try (FsrContext context = FsrContext.create(device.api, picked, 1280, 720, 1920, 1080, true)) {
                    String runs = context.describe();
                    System.out.println("[chimera] for " + wanted + " AMD runs " + runs);
                    assertEquals(picked.name(), runs.substring(0, runs.indexOf(",")));
                }
            }
        }
    }
}
