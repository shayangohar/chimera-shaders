// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import com.google.gson.GsonBuilder;
import net.chimera.testing.TestPacks;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/**
 * Rewrites each pack's shader files in ways that change no meaning ({@link ShaderRewordings}) and compares what
 * Chimera makes of them: every program must run as before and compile to the same SPIR-V. Writes the differences to
 * {@code build/wording-sweep/<pack>.json}, both sides of each beside it, and summary.md.
 *
 * Run {@code gradlew wordingSweep} with the packs as {@code optionSweep} takes them;
 * {@code -Pchimera.sweep.wording=<name>;<name>} tries single rewordings.
 */
@Tag("wording")
final class WordingSweepTest {
    private static final Path OUTPUT = Path.of("build", "wording-sweep");
    private static final int LISTED = 6;

    /** What Chimera made of one wording of a pack. */
    private record Outcome(SortedMap<String, List<String>> rejected, SortedSet<String> failures,
                           ConvertedOutputSnapshot shaders, String error) {}

    /** How a rewording's outcome differs from the pack as written. */
    record Difference(SortedMap<String, List<String>> newlyRejected, SortedSet<String> newFailures,
                      SortedSet<String> changedShaders, String error) {
        boolean none() {
            return newlyRejected.isEmpty() && newFailures.isEmpty() && changedShaders.isEmpty() && error == null;
        }
    }

    @Test
    void sweep() throws Exception {
        String filter = System.getProperty("chimera.sweep.packs", "").toLowerCase(Locale.ROOT);
        List<Path> packs = TestPacks.corpus().stream().filter(pack -> filter.isBlank()
                || Stream.of(filter.split(";")).anyMatch(pack.getFileName().toString().toLowerCase(Locale.ROOT)
                ::contains)).toList();
        int threads = Math.max(1, Math.min(6, Runtime.getRuntime().availableProcessors() / 2));
        List<String> summaries = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<String>> pending = new ArrayList<>();
            for (Path pack : packs) pending.add(pool.submit(() -> sweepPack(pack)));
            for (Future<String> summary : pending) summaries.add(summary.get());
        }
        Files.writeString(Files.createDirectories(OUTPUT).resolve("summary.md"),
                "# Wording sweep\n" + String.join("", summaries));
    }

    private static String sweepPack(Path pack) throws IOException {
        String name = pack.getFileName().toString();
        Outcome written = evaluate(copy(pack, "as-written", UnaryOperator.identity()));
        Map<String, UnaryOperator<String>> chosen = chosen();
        Map<String, Difference> differences = new LinkedHashMap<>();
        if (!chosen.isEmpty()) {
            chosen.forEach((wording, rewording) -> compare(pack, wording, rewording, written, differences));
        } else {
            ShaderRewordings.grouped().forEach((wording, rewording) ->
                    compare(pack, wording, rewording, written, differences));
            // only a pack that differs is worth trying one rewording at a time
            if (differences.values().stream().anyMatch(difference -> !difference.none())) {
                ShaderRewordings.all().forEach((wording, rewording) ->
                        compare(pack, wording, rewording, written, differences));
            }
        }
        differences.values().removeIf(Difference::none);
        Files.writeString(Files.createDirectories(OUTPUT).resolve(name + ".json"), new GsonBuilder()
                .setPrettyPrinting().disableHtmlEscaping().create().toJson(differences));
        System.out.printf("[chimera] wording sweep %s: %d rewordings differ %s%n", name, differences.size(),
                differences.keySet());
        return markdown(name, written, differences);
    }

    /** The rewordings {@code chimera.sweep.wording} names; empty for the default run. */
    private static Map<String, UnaryOperator<String>> chosen() {
        List<String> names = List.of(System.getProperty("chimera.sweep.wording", "").split(";"));
        Map<String, UnaryOperator<String>> chosen = new LinkedHashMap<>(ShaderRewordings.all());
        chosen.keySet().retainAll(names);
        return chosen;
    }

    private static void compare(Path pack, String wording, UnaryOperator<String> rewording, Outcome written,
                                Map<String, Difference> differences) {
        Outcome reworded = evaluate(copy(pack, wording, rewording));
        SortedMap<String, List<String>> rejected = new TreeMap<>(reworded.rejected());
        rejected.keySet().removeAll(written.rejected().keySet());
        SortedSet<String> failures = new TreeSet<>(reworded.failures());
        failures.removeAll(written.failures());
        SortedSet<String> changed = wording.equals(ShaderRewordings.SHADOWING_NAMES) ? new TreeSet<>()
                : written.shaders().spirvChanges(reworded.shaders());
        Path folder = OUTPUT.resolve("shaders").resolve(pack.getFileName().toString()).resolve(wording);
        changed.stream().limit(LISTED).forEach(key -> written.shaders().writeBoth(reworded.shaders(), key, folder));
        differences.put(wording, new Difference(rejected, failures, changed, reworded.error()));
    }

    private static Outcome evaluate(Path pack) {
        ConvertedOutputSnapshot shaders = new ConvertedOutputSnapshot(pack.getFileName().toString());
        SortedMap<String, List<String>> rejected = new TreeMap<>();
        try (PackSource.LoadResult loaded = PackSource.loadResult(pack)) {
            PackProbe.Analysis analysis = PackProbe.analyze(pack, loaded);
            for (String program : PackCompileTest.rejectedProgramsIn(loaded.shadersDir(), analysis)) {
                rejected.put(program, PackCompileTest.rejectionReasons(analysis, program));
            }
            SortedSet<String> failures = new TreeSet<>();
            for (String failure : PackCompileTest.run(pack, loaded.shadersDir(), analysis, shaders).failures()) {
                // drop the dump path, and the line, which a rewording moves
                failures.add(failure.replaceAll(" \\[[^\\]]*]$", "").replaceAll("\\.([a-z]sh):\\d+:", ".$1:"));
            }
            return new Outcome(rejected, failures, shaders, null);
        } catch (RuntimeException | AssertionError failure) {
            return new Outcome(rejected, new TreeSet<>(), shaders, failure.toString());
        }
    }

    /** The pack as a folder, with {@code rewording} applied to each shader file. */
    private static Path copy(Path pack, String wording, UnaryOperator<String> rewording) {
        Path target = OUTPUT.resolve("packs").resolve(wording).resolve(pack.getFileName().toString()
                .replaceAll("\\.zip$", ""));
        try (FileSystem zip = FileSystems.newFileSystem(pack)) {
            deleteTree(target);
            Path root = zip.getPath("/");
            List<Path> files;
            try (Stream<Path> all = Files.walk(root)) {
                files = all.filter(Files::isRegularFile).toList();
            }
            // a zip may keep its shaders folder inside another
            Path shaders = root.resolve(PackSource.findShadersPrefix(files.stream()
                    .map(file -> root.relativize(file).toString()).toList()) + "shaders");
            for (Path file : files) {
                if (!file.startsWith(shaders)) continue;
                Path to = target.resolve("shaders").resolve(shaders.relativize(file).toString());
                Files.createDirectories(to.getParent());
                byte[] bytes = Files.readAllBytes(file);
                // one character a byte, so any encoding survives
                Files.write(to, !shader(file) ? bytes : rewording.apply(new String(bytes,
                        StandardCharsets.ISO_8859_1)).getBytes(StandardCharsets.ISO_8859_1));
            }
            return target;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static void deleteTree(Path folder) throws IOException {
        if (!Files.exists(folder)) return;
        try (Stream<Path> paths = Files.walk(folder)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
        }
    }

    private static boolean shader(Path file) {
        return file.getFileName().toString().matches("(?i).*\\.(?:glsl|inc|vsh|fsh|gsh|csh|tcs|tes|vert|frag|h)");
    }

    private static String markdown(String pack, Outcome written, Map<String, Difference> differences) {
        StringBuilder text = new StringBuilder("\n## ").append(pack).append("\n\nAs written: ")
                .append(written.shaders().size()).append(" shaders, rejects ").append(written.rejected().keySet())
                .append(", fails ").append(written.failures().size())
                .append(written.error() == null ? "" : ", error " + written.error()).append(".\n");
        if (differences.isEmpty()) text.append("No rewording changes anything.\n");
        differences.forEach((wording, difference) -> {
            text.append("- **").append(wording).append("**: ").append(difference.newlyRejected().size())
                    .append(" lost, ").append(difference.newFailures().size()).append(" fail, ")
                    .append(difference.changedShaders().size()).append(" compile differently");
            if (difference.error() != null) text.append("\n  - error: ").append(difference.error());
            difference.newlyRejected().entrySet().stream().limit(LISTED).forEach(entry ->
                    text.append("\n  - rejects ").append(entry.getKey()).append(": ").append(entry.getValue()));
            difference.newFailures().stream().limit(LISTED).forEach(failure ->
                    text.append("\n  - fails ").append(failure));
            difference.changedShaders().stream().limit(LISTED).forEach(key ->
                    text.append("\n  - changes ").append(key));
            text.append('\n');
        });
        return text.toString();
    }
}
