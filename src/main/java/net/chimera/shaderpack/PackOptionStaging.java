// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import net.chimera.shaderpack.options.OptionFile;
import net.chimera.shaderpack.options.OptionSet;
import net.chimera.shaderpack.options.OptionValues;
import net.chimera.shaderpack.options.PendingOptions;
import net.chimera.shaderpack.options.ShaderPackOptions;
import net.chimera.upscale.Upscaler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * Applies the player's option values to a pack's sources before anything reads them, editing the declaring lines
 * as Iris does. A folder pack is copied first, since the folder is the player's. {@code chimera.option.*} JVM
 * properties override declared options, toggles also taking 1 and 0; any other stays a locked macro.
 */
final class PackOptionStaging {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");

    private PackOptionStaging() {}

    /** Sources after staging, with the options they were staged with. */
    record Staged(Path shadersDir, Path temporaryRoot, StagedOptions options) {}

    /**
     * Applies the option file's values, with {@code pending} on top or none on a reset, and returns the tree to
     * read; the option file then holds them. {@code temporaryRoot} is null for a folder pack.
     */
    static Staged stage(Path packPath, Path shadersDir, Path temporaryRoot, PendingOptions.Drained pending,
                        List<String> deviations) {
        Stored stored = stored(packPath, pending, deviations);
        ShaderPackOptions pack = ShaderPackOptions.load(shadersDir, stored.values());
        StagedOptions options = withOverrides(pack, stored.readable(), deviations);
        Map<String, String> edits = patched(options.dlss(), pack, pack.editedFiles(options.applied()));
        if (edits.isEmpty()) return new Staged(shadersDir, temporaryRoot, options);
        return writeEdits(shadersDir, temporaryRoot, edits, options, deviations);
    }

    /** {@code edits} with DLSS's patches on top. */
    private static Map<String, String> patched(DlssPackOverrides.Overrides dlss, ShaderPackOptions pack,
                                               Map<String, String> edits) {
        if (dlss.patches().isEmpty()) return edits;
        Map<String, String> patched = new TreeMap<>(edits);
        for (DlssPackOverrides.SourcePatch patch : dlss.patches()) {
            String text = patched.containsKey(patch.file()) ? patched.get(patch.file()) : pack.sourceText(patch.file());
            String result = patch.applyTo(text);
            // the family checked the player's values and its own; only a -Dchimera.option edit takes the line
            if (result == null) {
                LOGGER.warn("[chimera] {}: {} lacks the patched line; pack TAA may stay on", Upscaler.name(),
                        patch.file());
            } else {
                patched.put(patch.file(), result);
            }
        }
        return patched;
    }

    /** Stored values and whether the option file was readable; an unreadable file is left as is. */
    private record Stored(Map<String, String> values, boolean readable) {}

    private static Stored stored(Path packPath, PendingOptions.Drained pending, List<String> deviations) {
        Map<String, String> values = new TreeMap<>();
        if (pending.reset()) return new Stored(values, true);
        boolean readable = true;
        Path file = packPath == null ? null : OptionFile.of(packPath);
        if (file != null && Files.isRegularFile(file)) {
            try {
                values.putAll(OptionFile.readStrict(file));
            } catch (IOException unreadable) {
                // Iris refuses an unreadable file instead of rewriting it; leave it for the player to fix
                LOGGER.warn("[chimera] cannot read the option file {}: {}", file, unreadable.getMessage());
                deviations.add("PACK_OPTION_FILE_UNREADABLE");
                readable = false;
            }
        }
        values.putAll(pending.values());
        return new Stored(values, readable);
    }

    /** Stored values with JVM overrides for declared options on top, then DLSS's but where a JVM override set one. */
    private static StagedOptions withOverrides(ShaderPackOptions pack, boolean fileReadable, List<String> deviations) {
        OptionValues applied = pack.values().copy();
        Map<String, String> undeclared = new TreeMap<>();
        Set<String> overridden = new TreeSet<>();
        PackOptionSources.systemOverrides().forEach((name, text) -> {
            String declared = declaredText(pack.options(), name, text);
            if (declared == null) {
                undeclared.put(name, text);
            } else {
                applied.apply(Map.of(name, declared));
                overridden.add(name);
            }
        });
        applied.changes().keySet().forEach(name -> deviations.add("PACK_OPTION_OVERRIDE:" + name));
        // the profile the player chose disables its programs, whatever DLSS's values match
        Set<String> disabled = new TreeSet<>(pack.profileDisabledPrograms(applied));
        DlssPackOverrides.Overrides dlss = DlssPackOverrides.Overrides.NONE;
        if (DlssPackOverrides.enabled()) {
            dlss = DlssPackOverrides.apply(DlssPackOverrides.forPack(pack), applied, overridden);
            dlss.previous().keySet().forEach(name -> deviations.add("DLSS_OPTION_OVERRIDE:" + name));
            dlss.skippedPrograms().forEach(name -> deviations.add("DLSS_PROGRAM_SKIPPED:" + name));
            dlss.patches().stream().map(DlssPackOverrides.SourcePatch::file).distinct()
                    .forEach(file -> deviations.add("DLSS_SOURCE_PATCHED:" + file));
            // the player turns an unknown pack's TAA off
            if (dlss.state() == DlssPackOverrides.TaaState.UNKNOWN) {
                LOGGER.warn("[chimera] {}: {}; turn off {} in its settings", Upscaler.name(), dlss.status(),
                        dlss.describe());
            } else {
                LOGGER.info("[chimera] {}: {}", Upscaler.name(), dlss.status());
                if (!dlss.lost().isEmpty()) LOGGER.warn("[chimera] {}: {}", Upscaler.name(), dlss.lost());
                if (!dlss.isEmpty()) LOGGER.debug("[chimera] {} sets {}", Upscaler.name(), dlss.describe());
            }
        }
        disabled.addAll(dlss.skippedPrograms());
        return new StagedOptions(pack, applied, undeclared, disabled, fileReadable, dlss);
    }

    /** Writes edited lines into the extracted tree, or into a copy of a folder pack. */
    private static Staged writeEdits(Path shadersDir, Path temporaryRoot, Map<String, String> edits,
                                     StagedOptions options, List<String> deviations) {
        Path root = temporaryRoot;
        try {
            if (root == null) {
                root = PackTemporaryRoots.create();
                copyTree(shadersDir, root.resolve("shaders"));
            }
            Path staged = root.resolve("shaders");
            for (Map.Entry<String, String> edit : edits.entrySet()) {
                Files.writeString(staged.resolve(edit.getKey().substring(1)), edit.getValue(), StandardCharsets.UTF_8);
            }
            return new Staged(staged, root, options);
        } catch (IOException failure) {
            LOGGER.warn("[chimera] pack options cannot be applied to {}: {}", shadersDir, failure.getMessage());
            deviations.add("PACK_OPTION_STAGING_FAILED");
            if (temporaryRoot == null) {
                PackTemporaryRoots.delete(root);
                return new Staged(shadersDir, null, options);
            }
            return new Staged(root.resolve("shaders"), root, options);
        }
    }

    /** Option file text a JVM override means for a declared option; null if it isn't one. */
    private static String declaredText(OptionSet options, String name, String text) {
        if (options.isChoice(name)) return text;
        if (!options.isToggle(name)) return null;
        return switch (text.trim().toLowerCase(Locale.ROOT)) {
            case "true", "1" -> "true";
            case "false", "0" -> "false";
            default -> null;
        };
    }

    /** Copies a folder pack's sources, following linked folders as an in-place read would. */
    private static void copyTree(Path source, Path target) throws IOException {
        try (Stream<Path> paths = Files.walk(source, FileVisitOption.FOLLOW_LINKS)) {
            for (Path path : (Iterable<Path>) paths::iterator) {
                Path destination = target.resolve(source.relativize(path).toString());
                if (Files.isDirectory(path)) {
                    Files.createDirectories(destination);
                } else {
                    Files.copy(path, destination);
                }
            }
        }
    }
}
