// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Where Chimera looks for the driver's NGX core. */
final class NgxCoreTest {
    @Test
    void aFailedAdapterLookupLeavesTheRegistry(@TempDir Path folder) throws IOException {
        Path core = Files.createFile(folder.resolve("nvngx.dll"));
        Supplier<List<String>> failing = () -> {
            throw new IllegalStateException("no adapters");
        };
        assertEquals(core, NgxCore.firstCore(failing, () -> List.of(folder.toString()), Files::isRegularFile));
    }

    @Test
    void onlyAbsoluteDirectoriesAreSearched() {
        assertNull(NgxCore.firstCore(() -> List.of("", "drivers", "bad\u0000"), List::of, path -> true));
    }
}
