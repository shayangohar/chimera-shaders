// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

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
import net.chimera.fsr.Fsr;
import net.chimera.shaderpack.options.PendingOptions;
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
                    Split split = Split.of(pack, loaded);
                    found.put(pack.getFileName().toString(), describe(split.plan()));
                    // FSR would stay after final
                    if (split.plan().splits()) assertNull(split.fsrRefusal(), pack.toString());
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

    /** E-LITE's 16-bit colour without HDR is RGBA16, which AMD has no name for: FSR stays after final, DLSS splits. */
    @Test
    void aSettingWhoseColourFsrCantReadKeepsItAfterFinal() throws Exception {
        Path pack = TestPacks.corpus().stream().filter(path -> path.getFileName().toString().contains("E-LITE"))
                .findFirst().orElse(null);
        assumeTrue(pack != null, "E-LITE is in the corpus");
        boolean was = DlssPackOverrides.enabled();
        DlssPackOverrides.setEnabled(true);
        try (PackSource.LoadResult loaded = PackSource.loadResult(pack, "minecraft:overworld",
                new PendingOptions.Drained(Map.of("HDR", "false", "COLOR_BITS", "16"), false))) {
            Split split = Split.of(pack, loaded);
            assertTrue(split.plan().splits(), split.plan().refusal());
            assertEquals(IrisColorFormats.of("RGBA16").vkFormat(), split.format());
            assertEquals("AMD FSR can't read colortex1", split.fsrRefusal());
        } finally {
            DlssPackOverrides.setEnabled(was);
        }
    }

    /** A pack's split, and what its colour is stored in there. */
    private record Split(DlssSplitPlan plan, PackPlan pack, PackTargetGraphPlan graph) {
        static Split of(Path path, PackSource.LoadResult loaded) throws Exception {
            PackProbe.Analysis analysis = PackProbe.analyze(path, loaded);
            PackPlan plan = analysis.plan();
            PackTargetGraphPlan graph = PackTargetGraphPlan.build(plan.activePrograms(), analysis.config(),
                    plan.resources(), 1280, 720, 8, 16384);
            Set<String> computes = new TreeSet<>();
            analysis.passComputes().computes().stream().map(PassComputePlan.PassCompute::pass)
                    .filter(pass -> !PassComputePlan.isSetup(pass) && !PassComputePlan.isShadowcomp(pass))
                    .forEach(computes::add);
            return new Split(DlssSplitPlan.of(loaded.options().dlss().family(), plan.activePrograms(), graph,
                    plan.resources(), computes), plan, graph);
        }

        int format() {
            return graph.target(plan.colour()).format();
        }

        String fsrRefusal() {
            return plan.colourRefusal("AMD FSR", Fsr.reads(format()), false, pack.activePrograms(),
                    pack.resources());
        }
    }

    private static String describe(DlssSplitPlan split) {
        if (!split.splits()) return "after final: " + split.refusal();
        return "after " + split.stage() + " (colortex" + split.colour() + "), tail " + String.join(" ", split.tail())
                + ", seeds " + split.seeds()
                + (split.depthSeeds().isEmpty() ? "" : " " + split.depthSeeds())
                + (split.carried().isEmpty() ? "" : ", carries " + split.carried());
    }
}
