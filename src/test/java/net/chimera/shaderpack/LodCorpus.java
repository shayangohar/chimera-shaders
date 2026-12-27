// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import net.chimera.testing.TestPacks;

/**
 * The corpus packs once more with Distant Horizons drawing, in each dimension they have sources for: the dh_* programs
 * have to compile around the LODs, and every other program still run. Only sources new to the pack compile, as all
 * else has compiled without it.
 */
final class LodCorpus {
    private static final List<String> DIMENSIONS = List.of("minecraft:overworld", "minecraft:the_nether",
            "minecraft:the_end");
    /** As PackCompileTest.PACK_DEFECTS, for what only Distant Horizons or another dimension brings out. */
    private static final Map<String, String> PACK_DEFECTS = Map.of(
            // it reads the light before it declares it, in the Nether and the End
            "Glimmer-v1.5.2.zip clrwl_gbuffers", "lightmap",
            // it writes a varying its DH branch never declares
            "Spring v2 261019.zip dh_shadow", "vWorldDis");

    private LodCorpus() {}

    /** The admission baseline of the current device profile: what the first one lacks, by pack. */
    static Path baselinePath() {
        String profile = PackDevice.current().profile();
        return TestPacks.baseline("pack_admission_lods" + (profile.equals(PackDevice.DEFAULT_PROFILE)
                ? "" : "-" + profile));
    }

    /**
     * Checks one pack after its checks without Distant Horizons, which made {@code without} and rejected
     * {@code known}. What only this rejects has to match {@code baseline}; a pack it lacks rejects nothing more.
     */
    static void check(Path pack, PackProbe.Analysis without, Set<String> known,
                      Map<String, TreeSet<String>> baseline, Map<String, TreeSet<String>> recorded,
                      List<String> failures) {
        String key = pack.getFileName().toString();
        long start = System.nanoTime();
        Set<List<String>> compiled = new HashSet<>();
        without.plan().programs().forEach(program -> compiled.add(sources(program)));
        without.passComputes().computes().stream().filter(PassComputePlan.PassCompute::supported)
                .forEach(compute -> compiled.add(List.of(compute.source())));
        int before = compiled.size();
        TreeSet<String> rejected = new TreeSet<>();
        List<String> broken = new ArrayList<>();
        PackEngineDefines.setDistantHorizons(true);
        try (PackSource.LoadResult loaded = PackSource.loadResult(pack)) {
            Set<String> folders = new HashSet<>();
            for (String dimension : DIMENSIONS) {
                loaded.selectDimension(dimension);
                String folder = loaded.selectedVariantFolder();
                if (!folders.add(folder)) continue;
                String place = dimension.equals(DIMENSIONS.get(0)) ? "" : " in " + folder;
                PackProbe.Analysis analysis = PackProbe.analyze(pack, loaded);
                if (analysis.plan() == null) {
                    failures.add(key + place + ": no plan with Distant Horizons");
                    continue;
                }
                PackCompileTest.rejectedProgramsIn(loaded.shadersDir(), analysis).stream()
                        .filter(name -> name.startsWith("dh_") || !known.contains(name))
                        .forEach(name -> rejected.add(name + place));
                ClipDepthTest.checkPack(pack, analysis, failures);
                broken.addAll(compile(pack, analysis, compiled, place.isEmpty()));
            }
        } finally {
            PackEngineDefines.setDistantHorizons(false);
        }
        System.out.printf("[chimera] pack with LODs %s: %d new sources, %d failures, rejected %s, %d ms%n", key,
                compiled.size() - before, broken.size(), rejected, (System.nanoTime() - start) / 1_000_000);
        broken.stream().filter(failure -> !defect(key, failure)).distinct()
                .forEach(failure -> failures.add(key + " with LODs " + failure));
        PACK_DEFECTS.keySet().stream().filter(defect -> defect.startsWith(key + " ")
                        && broken.stream().noneMatch(failure -> defect(key, failure)))
                .forEach(defect -> failures.add(defect + " no longer fails; drop it from LodCorpus.PACK_DEFECTS"));
        if (Boolean.getBoolean("chimera.packCompile.updateAdmission")) {
            recorded.put(key, rejected);
        } else if (!rejected.equals(baseline.getOrDefault(key, new TreeSet<>()))) {
            failures.add(key + ": Distant Horizons rejects " + rejected + ", recorded as "
                    + baseline.getOrDefault(key, new TreeSet<>()));
        }
    }

    /** Compiles the programs and pass computes whose sources {@code compiled} lacks; returns the failures. */
    private static List<String> compile(Path pack, PackProbe.Analysis analysis, Set<List<String>> compiled,
                                        boolean variants) {
        Set<String> changed = new HashSet<>();
        for (PackProgramPlan program : analysis.plan().activePrograms()) {
            if (compiled.add(sources(program))) changed.add(program.name());
        }
        List<String> failures = new ArrayList<>(PackCompileTest.compilePrograms(pack, analysis, changed::contains,
                variants));
        for (PassComputePlan.PassCompute compute : analysis.passComputes().computes()) {
            if (!compute.supported() || !compiled.add(List.of(compute.source()))) continue;
            Map<String, Integer> written = new LinkedHashMap<>();
            compute.values().forEach(value -> written.put(value.name(), value.offset()));
            String error = PackCompileTest.compileComputeValues(compute.source(), PassComputePlan.VALUES_BLOCK,
                    written);
            if (error != null) failures.add(compute.name() + ": " + error);
        }
        return failures;
    }

    private static List<String> sources(PackProgramPlan program) {
        List<String> sources = new ArrayList<>();
        sources.add(String.valueOf(program.convertedVertex()));
        program.betweenStages().present().forEach(stage -> sources.add(stage.source()));
        sources.add(String.valueOf(program.convertedFragment()));
        return sources;
    }

    private static boolean defect(String pack, String failure) {
        return PACK_DEFECTS.entrySet().stream().anyMatch(defect ->
                failure.startsWith(defect.getKey().substring(defect.getKey().lastIndexOf(' ') + 1) + " ")
                        && defect.getKey().startsWith(pack + " ") && failure.contains("'" + defect.getValue() + "'"));
    }
}
