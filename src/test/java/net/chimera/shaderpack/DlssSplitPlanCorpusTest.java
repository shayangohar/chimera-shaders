// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import net.chimera.testing.TestPacks;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Where DLSS splits each corpus pack's post chain, held against a recorded list so that a rule change shows in
 * review; {@code -Pchimera.snapshot.update=true} records the packs this run reads.
 */
@Tag("packs")
final class DlssSplitPlanCorpusTest {
    @Test
    void everyCorpusPackSplitsAsRecorded() throws Exception {
        Map<String, String> found = new TreeMap<>();
        boolean was = DlssPackOverrides.enabled();
        DlssPackOverrides.setEnabled(true);
        try {
            for (Path pack : TestPacks.corpus()) {
                try (PackSource.LoadResult loaded = PackSource.loadResult(pack)) {
                    String family = loaded.options().dlss().family();
                    if (family.isEmpty()) continue;
                    PackProbe.Analysis analysis = PackProbe.analyze(pack, loaded);
                    PackPlan plan = analysis.plan();
                    PackTargetGraphPlan graph = PackTargetGraphPlan.build(plan.activePrograms(), analysis.config(),
                            plan.resources(), 1280, 720, 8, 16384);
                    Set<String> computes = new TreeSet<>();
                    analysis.passComputes().computes().stream().map(PassComputePlan.PassCompute::pass)
                            .filter(pass -> !PassComputePlan.isSetup(pass) && !PassComputePlan.isShadowcomp(pass))
                            .forEach(computes::add);
                    DlssSplitPlan split = DlssSplitPlan.of(family, plan.activePrograms(), graph, plan.resources(),
                            computes);
                    found.put(pack.getFileName().toString(), describe(split));
                    // FSR upscales no alpha, so a pass that reads it would keep FSR after final
                    if (split.splits()) {
                        assertNull(split.alphaReader(plan.activePrograms(), plan.resources()), pack + " reads alpha");
                    }
                }
            }
        } finally {
            DlssPackOverrides.setEnabled(was);
        }
        Path baseline = TestPacks.baseline("dlss_split");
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
        found.forEach((pack, split) -> {
            String expected = recorded.get(pack);
            if (!split.equals(expected)) differences.add(pack + ": " + expected + " -> " + split);
        });
        assertTrue(differences.isEmpty(), "DLSS's splits differ from " + baseline
                + " (run with -Pchimera.snapshot.update=true):\n  " + String.join("\n  ", differences));
    }

    private static String describe(DlssSplitPlan split) {
        if (!split.splits()) return "after final: " + split.refusal();
        return "after " + split.stage() + " (colortex" + split.colour() + "), tail " + String.join(" ", split.tail())
                + ", seeds " + split.seeds()
                + (split.depthSeeds().isEmpty() ? "" : " " + split.depthSeeds())
                + (split.carried().isEmpty() ? "" : ", carries " + split.carried());
    }
}
