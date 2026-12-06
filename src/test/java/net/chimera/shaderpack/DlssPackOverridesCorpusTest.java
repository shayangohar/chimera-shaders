// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;
import net.chimera.testing.TestPacks;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The overrides DLSS sets for each corpus pack, held against a recorded list so that a rule change shows in review;
 * {@code -Pchimera.snapshot.update=true} records the packs this run reads.
 */
@Tag("packs")
final class DlssPackOverridesCorpusTest {
    @Test
    void everyCorpusPackTakesItsRecordedOverrides() throws Exception {
        Map<String, String> found = new TreeMap<>();
        for (Path pack : TestPacks.corpus()) {
            try (PackSource.LoadResult loaded = PackSource.loadResult(pack)) {
                DlssPackOverrides.Overrides overrides = DlssPackOverrides.forPack(loaded.options().pack().options());
                found.put(pack.getFileName().toString(),
                        overrides.isEmpty() ? "none" : overrides.family() + ": " + overrides.describe());
            }
        }
        Path baseline = TestPacks.baseline("dlss_overrides");
        Map<String, String> recorded = new TreeMap<>();
        if (Files.isRegularFile(baseline)) {
            JsonParser.parseString(Files.readString(baseline, StandardCharsets.UTF_8)).getAsJsonObject().entrySet()
                    .forEach(entry -> recorded.put(entry.getKey(), entry.getValue().getAsString()));
        }
        if (Boolean.getBoolean("chimera.snapshot.update")) {
            recorded.putAll(found);
            Files.writeString(baseline, new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()
                    .toJson(recorded) + "\n", StandardCharsets.UTF_8);
            return;
        }
        List<String> differences = new ArrayList<>();
        found.forEach((pack, overrides) -> {
            String expected = recorded.get(pack);
            if (!overrides.equals(expected)) differences.add(pack + ": " + expected + " -> " + overrides);
        });
        assertTrue(differences.isEmpty(), "DLSS's overrides differ from " + baseline
                + " (run with -Pchimera.snapshot.update=true):\n  " + String.join("\n  ", differences));
    }
}
