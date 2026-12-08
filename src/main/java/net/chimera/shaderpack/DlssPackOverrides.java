// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import net.chimera.shaderpack.options.OptionSet;
import net.chimera.shaderpack.options.OptionValues;
import net.chimera.shaderpack.options.PackLanguage;
import net.chimera.shaderpack.options.ShaderOption;
import net.chimera.shaderpack.options.ShaderPackOptions;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * The option values that turn a pack's own TAA, jitter and render scale off while DLSS does that work, by pack
 * family. Names collide between packs (BSL's TAA_MODE picks a mode, Rethinking Voxels' turns TAA off), so a family
 * is told apart by what it declares. Decided once per pack load and never written to the player's option file. A pack
 * no family covers has its settings that read as TAA named, for the player to turn off.
 */
public final class DlssPackOverrides {
    private static volatile boolean enabled;
    private static final Pattern WORD_BREAK = Pattern.compile("_+|(?<=[a-z0-9])(?=[A-Z])");
    /** Words that make TEMPORAL mean an anti-aliasing filter, not a denoiser's or a light's accumulation. */
    private static final Set<String> TEMPORAL_FILTER_WORDS = Set.of("AA", "ANTIALIASING", "FILTER", "REPROJECTION",
            "UPSCALE", "UPSCALING");
    /** Words of another effect, whose temporal filter or upscaling DLSS doesn't replace. */
    private static final Set<String> OTHER_EFFECT_WORDS = Set.of("CLOUD", "CLOUDS", "GI", "SSGI", "RTGI", "PTGI",
            "AO", "SSAO", "HBAO", "GTAO", "VL", "VOLUMETRIC", "VOLUMETRICS", "FOG", "SSR", "REFLECTION", "REFLECTIONS",
            "SHADOW", "SHADOWS", "DENOISE", "DENOISER", "DENOISING", "LIGHTING");
    /** Words that make an off toggle mean the effect runs. */
    private static final Set<String> NEGATING_WORDS = Set.of("NO", "DISABLE", "DISABLED");
    private static final Pattern TAA_LABEL = Pattern.compile("(?i)\\bTAAU?\\b");
    private static final Pattern TEMPORAL_LABEL = Pattern.compile(
            "(?i)temporal[ -]?(anti|aa\\b|filter|upscal|reprojection)");

    /** What a load left of a pack's own TAA while DLSS runs. */
    public enum TaaState {
        /** Off: a family's values turned it off, or the player's settings already had. */
        OFF,
        /** Down as far as the pack's settings go; it still keeps some history. */
        PARTIAL,
        /** Settings that read as TAA, which no family covers; the player turns them off. */
        UNKNOWN,
        /** No TAA found. */
        NONE
    }

    /**
     * An edit to a pack file no setting reaches: {@code anchor}, which must occur once, becomes {@code replacement}.
     * {@code file} is pack-relative, as the option scan reads it.
     */
    public record SourcePatch(String file, String anchor, String replacement) {
        /** {@code text} patched, or null where the anchor isn't there exactly once. */
        String applyTo(String text) {
            int at = text == null ? -1 : text.indexOf(anchor);
            if (at < 0 || text.indexOf(anchor, at + 1) >= 0) return null;
            return text.substring(0, at) + replacement + text.substring(at + anchor.length());
        }
    }

    /**
     * A family: what tells it apart, the option values it takes, the uniforms it zeroes, the programs it skips, the
     * patch that turns its TAA off where no setting does and, failing that, what remains.
     */
    record Family(String name, Predicate<OptionSet> matches, Map<String, String> options, Set<String> zeroedUniforms,
                  Set<String> skippedPrograms, String remains, SourcePatch patch) {
        Family remaining(String what) {
            return new Family(name, matches, options, zeroedUniforms, skippedPrograms, what, patch);
        }

        Family patched(SourcePatch with) {
            return new Family(name, matches, options, zeroedUniforms, skippedPrograms, remains, with);
        }
    }

    /**
     * A pack's overrides: its family, or the settings that turned an unknown pack's TAA off, and what they leave of
     * its TAA; the option values DLSS holds, what those it changed held before, the custom uniforms read as zero, the
     * programs skipped by name or folder/name, what remains of a partial TAA, an unknown pack's settings that read as
     * TAA with their values, and the patches its files take.
     */
    public record Overrides(String family, TaaState state, Map<String, String> options, Map<String, String> previous,
                            Set<String> zeroedUniforms, Set<String> skippedPrograms, String remains,
                            Map<String, String> unknown, List<SourcePatch> patches) {
        public static final Overrides NONE = new Overrides("", TaaState.NONE, Map.of(), Map.of(), Set.of(), Set.of(),
                "", Map.of(), List.of());

        public Overrides {
            options = Map.copyOf(options);
            previous = Map.copyOf(previous);
            zeroedUniforms = Set.copyOf(zeroedUniforms);
            skippedPrograms = Set.copyOf(skippedPrograms);
            unknown = Map.copyOf(unknown);
            patches = List.copyOf(patches);
        }

        public boolean isEmpty() {
            return options.isEmpty() && zeroedUniforms.isEmpty() && skippedPrograms.isEmpty() && patches.isEmpty();
        }

        /**
         * {@code TAA_DEFINE=0, uniform taaOffset=0, !world0/composite79, patch /program/post/temporal.fsh}, or an
         * unknown pack's TAA settings.
         */
        public String describe() {
            List<String> parts = new ArrayList<>();
            new TreeMap<>(options).forEach((name, value) -> parts.add(name + "=" + value));
            zeroedUniforms.stream().sorted().forEach(name -> parts.add("uniform " + name + "=0"));
            skippedPrograms.stream().sorted().forEach(name -> parts.add("!" + name));
            patches.forEach(patch -> parts.add("patch " + patch.file()));
            new TreeMap<>(unknown).forEach((name, value) -> parts.add(name + "=" + value));
            return String.join(", ", parts);
        }

        /** For the load log and F3: {@code pack TAA off (BSL)}. */
        public String status() {
            return switch (state) {
                case OFF -> "pack TAA off (" + family + ")";
                case PARTIAL -> "pack TAA partial (" + family + ")";
                case UNKNOWN -> "pack TAA unknown (" + String.join(", ", new TreeSet<>(unknown.keySet())) + ")";
                case NONE -> "no pack TAA";
            };
        }
    }

    // first match wins, so a family that shares names with a later one comes first; read from each pack's source
    static final List<Family> FAMILIES = List.of(
            family("Complementary", choice("TAA_DEFINE", "-1", "0", "1"), "TAA_DEFINE=0"),
            // Rethinking Voxels, Spooklementary and Fantasy Reimagined, where TAA_MODE 0 is off
            family("Complementary r4", declares("TAA_MOVEMENT_IMPROVEMENT_FILTER").and(choice("TAA_MODE", "0", "1",
                    "2")), "TAA_MODE=0"),
            // BSL's TAA_MODE picks a mode
            family("BSL", declares("TAA_SELECTIVE").and(choice("TAA_MODE", "0", "1")).and(toggle("TAA")),
                    "TAA=false"),
            family("Alpha Piscium", declares("SETTING_TAA", "SETTING_TAA_JITTER"), "SETTING_TAA=false",
                    "SETTING_TAA_JITTER=false"),
            family("Noble", declares("RENDER_SCALE_OPTION").and(choice("TAA", "0", "1")), "TAA=0",
                    "RENDER_SCALE_OPTION=100"),
            // Kappa, Nostalgia and FastPBR always resolve through their TAAU, with no jitter in taaOffset; the patch
            // reads the frame's own pixel and returns before the history, leaving the tonemap and exposure the pass
            // also writes; its two-tap resample, unjittered, lands some rows and columns on their neighbour; where
            // it finds no line to patch, the settings keep the least history they can
            family("Kappa", declares("taaEnabled", "ResolutionScale", "TAAU_FXAA_PostPass"), "ResolutionScale=1.0",
                    "TAAU_FXAA_PostPass=false", "taaBlendWeight=1.00", "taaAntiFlicker=0.0", "uniform taaOffset")
                    .remaining("its temporal upscaler always runs and still blends some history into fine detail")
                    .patched(new SourcePatch("/program/post/temporal.fsh",
                            "vec4 SceneColor = TextureLanczosTonemapped(colortex0, AdjustedUV, Exposure);",
                            "vec4 SceneColor = vec4(InverseReinhard(saturate(texelFetch(colortex0,"
                                    + " ivec2(uv * viewSize), 0).rgb)) / Exposure, 1.0); return SceneColor.rgb;")),
            family("Vanilla Plus", toggle("taaEnabled"), "taaEnabled=false"),
            family("Photon", declares("TAAU", "TAAU_RENDER_SCALE").and(toggle("TAA")), "TAA=false", "TAAU=false"),
            family("Bliss", declares("TAA_UPSCALING").and(toggle("TAA")), "TAA=false", "TAA_UPSCALING=false"),
            // MakeUp and E-LITE: 1 still blends history
            family("MakeUp", choice("AA_TYPE", "0", "1", "2", "3").and(declares("SELECTIVE_TAA")
                    .or(declares("SELECTIVE_TAA_V2"))), "AA_TYPE=0"),
            family("AstraLex", choice("AA", "0", "1", "2", "3", "4", "5").and(declares("TAA_VERSION_1")), "AA=0"),
            family("Lux", choice("AA", "0", "1", "2"), "AA=0"),
            family("Super Duper Vanilla", choice("ANTI_ALIASING", "0", "1", "2", "3"), "ANTI_ALIASING=0"),
            // TAA_ENABLED alone leaves an unjittered temporal filter
            family("I Like Vanilla", choice("TEMPORAL_FILTER_ENABLED", "0", "1", "2").and(choice("TAA_ENABLED", "0",
                    "1")), "TEMPORAL_FILTER_ENABLED=0", "TAA_ENABLED=0"),
            family("Mellow", choice("TAA_MODE", "0", "1", "2", "3", "4").and(declares("TAA_OFFCENTER_REJECTION")),
                    "TAA_MODE=0"),
            family("Pixel Perfect", choice("TAA_MODE", "0", "1", "2").and(declares("TAA_HYBRID_TONEMAP")),
                    "TAA_MODE=0"),
            // AA_MODE 0 still runs the temporal pass
            family("Reverie", choice("AA_MODE", "0", "1", "2").and(toggle("DEBUG_DISABLE_TEMPORAL")), "AA_MODE=0",
                    "DEBUG_DISABLE_TEMPORAL=true"),
            family("Shrimple", toggle("EFFECT_TAA_ENABLED"), "EFFECT_TAA_ENABLED=false"),
            family("Escheridia", choice("TEMPORAL_REPROJECTION", "0", "1"), "TEMPORAL_REPROJECTION=0"),
            // Spring's TAA always blends; a whole blend factor, past its list, keeps the current frame alone
            family("Spring", declares("TAA_JITTER_AMOUNT", "TAA_CUSTOM_BLEND_FACTOR", "TAA_BLEND_FACTOR"),
                    "TAA_JITTER_AMOUNT=0.0", "TAA_CUSTOM_BLEND_FACTOR=true", "TAA_BLEND_FACTOR=1.0"),
            // Glimmer's switch names a composite89 it doesn't have, so its filter always runs
            family("Glimmer", declares("TEMPORAL_FILTER", "TAA_GLSL"), "!composite79", "!world0/composite79",
                    "!world1/composite79", "!world-1/composite79"),
            family("Visual Vibrance", declares("TEMPORAL_FILTER", "SSR_JITTER"), "TEMPORAL_FILTER=false"),
            // Bloop, DrDestens, Insanity, Sildurs, Solas, Auroras and packs like them
            family("TAA switch", toggle("TAA"), "TAA=false"));

    private DlssPackOverrides() {}

    /** Whether packs loading from now on take the overrides: DLSS was on when the load began. */
    public static void setEnabled(boolean on) {
        enabled = on;
    }

    public static boolean enabled() {
        return enabled;
    }

    /**
     * The overrides for {@code pack}: the first family it matches, for the names it declares; with none, the
     * settings on its screens that read as TAA.
     */
    static Overrides forPack(ShaderPackOptions pack) {
        OptionSet options = pack.options();
        for (Family family : FAMILIES) {
            if (!family.matches().test(options)) continue;
            Map<String, String> declared = new LinkedHashMap<>();
            family.options().forEach((name, value) -> {
                if (options.isToggle(name) || options.isChoice(name)) declared.put(name, value);
            });
            SourcePatch patch = family.patch();
            boolean patched = patch != null && patch.applyTo(pack.sourceText(patch.file())) != null;
            boolean off = family.remains() == null || patched;
            return new Overrides(family.name(), off ? TaaState.OFF : TaaState.PARTIAL, declared, Map.of(),
                    family.zeroedUniforms(), family.skippedPrograms(), off ? "" : family.remains(), Map.of(),
                    patched ? List.of(patch) : List.of());
        }
        Map<String, String> unknown = new TreeMap<>();
        temporalOptions(pack).forEach(name -> unknown.put(name, pack.values().effectiveText(name)));
        return unknown.isEmpty() ? Overrides.NONE : new Overrides("", TaaState.UNKNOWN, Map.of(), Map.of(), Set.of(),
                Set.of(), "", unknown, List.of());
    }

    /**
     * Sets {@code overrides} on {@code values} but for the names in {@code kept}, and returns what it holds with the
     * values it changed. A kept value that leaves the TAA on makes it partial. An unknown pack's TAA settings take
     * their values from {@code values}; those all off make it off.
     */
    static Overrides apply(Overrides overrides, OptionValues values, Set<String> kept) {
        Map<String, String> set = new TreeMap<>();
        Map<String, String> previous = new TreeMap<>();
        Set<String> keptOn = new TreeSet<>();
        overrides.options().forEach((name, value) -> {
            String current = values.effectiveText(name);
            if (kept.contains(name)) {
                if (!value.equals(current)) keptOn.add(name);
                return;
            }
            set.put(name, value);
            if (!value.equals(current)) previous.put(name, current);
        });
        values.apply(set);
        TaaState state = overrides.state();
        String family = overrides.family();
        String remains = overrides.remains();
        if (!keptOn.isEmpty()) {
            state = TaaState.PARTIAL;
            String held = "-Dchimera.option keeps " + String.join(", ", keptOn);
            remains = remains.isEmpty() ? held : remains + "; " + held;
        }
        Map<String, String> unknown = new TreeMap<>();
        Set<String> turnedOff = new TreeSet<>();
        overrides.unknown().keySet().forEach(name -> {
            if (turnedOff(values, name)) {
                turnedOff.add(name);
            } else {
                unknown.put(name, values.effectiveText(name));
            }
        });
        if (state == TaaState.UNKNOWN && unknown.isEmpty()) {
            state = TaaState.OFF;
            family = String.join(", ", turnedOff);
        }
        return new Overrides(family, state, set, previous, overrides.zeroedUniforms(), overrides.skippedPrograms(),
                remains, unknown, overrides.patches());
    }

    /** A toggle the player turned off, whose name doesn't say off means on: ENABLE_TAA, not NO_TAA. */
    private static boolean turnedOff(OptionValues values, String name) {
        return values.options().isToggle(name) && !values.toggleOrDefault(name)
                && words(name).stream().noneMatch(NEGATING_WORDS::contains);
    }

    /**
     * Settings a player can reach whose name or English label reads as TAA or a temporal anti-aliasing filter; a
     * TEMPORAL alone is often a denoiser's or the lighting's accumulation, which DLSS doesn't replace.
     */
    static Set<String> temporalOptions(ShaderPackOptions pack) {
        Set<String> shown = pack.menu().shownOptions();
        PackLanguage language = pack.language();
        Set<String> found = new TreeSet<>();
        pack.options().toggles().keySet().forEach(name -> {
            if (readsAsTaa(language, name, List.of())) found.add(name);
        });
        pack.options().choices().forEach((name, declared) -> {
            if (readsAsTaa(language, name, declared.option().values())) found.add(name);
        });
        // a setting no screen shows keeps its default, which the player can't change
        if (!shown.isEmpty()) found.retainAll(shown);
        return found;
    }

    /** A setting whose name, label or a value's label reads as TAA; one named for another effect never does. */
    private static boolean readsAsTaa(PackLanguage language, String name, List<String> values) {
        if (temporalName(name)) return true;
        if (otherEffect(words(name))) return false;
        return temporalLabel(language, "option." + name)
                || values.stream().anyMatch(value -> temporalLabel(language, "value." + name + "." + value));
    }

    /**
     * A name with the word TAA or TAAU, or TEMPORAL with a filter's word and no other effect's: TEMPORAL_FILTER,
     * but not TEMPORAL_AO, GI_TEMPORAL_FILTER or the clouds' CLOUDS_TEMPORAL_UPSCALING.
     */
    static boolean temporalName(String name) {
        List<String> words = words(name);
        return words.contains("TAA") || words.contains("TAAU") || words.contains("TEMPORAL")
                && words.stream().anyMatch(TEMPORAL_FILTER_WORDS::contains) && !otherEffect(words);
    }

    /** An English label with the word TAA, or a temporal filter's words and no other effect's. */
    private static boolean temporalLabel(PackLanguage language, String key) {
        return language.translate("en_us", key).map(text -> text.replaceAll("§.", ""))
                .filter(text -> TAA_LABEL.matcher(text).find()
                        || TEMPORAL_LABEL.matcher(text).find() && !otherEffect(upper(text.split("[^A-Za-z]+"))))
                .isPresent();
    }

    private static List<String> words(String name) {
        return upper(WORD_BREAK.split(name));
    }

    private static List<String> upper(String[] words) {
        return Arrays.stream(words).map(word -> word.toUpperCase(Locale.ROOT)).toList();
    }

    private static boolean otherEffect(List<String> words) {
        return words.stream().anyMatch(OTHER_EFFECT_WORDS::contains);
    }

    /**
     * A family from its settings: {@code NAME=value} sets an option, {@code uniform NAME} reads a custom uniform as
     * zero and {@code !PROGRAM} skips a program.
     */
    private static Family family(String name, Predicate<OptionSet> matches, String... settings) {
        Map<String, String> options = new LinkedHashMap<>();
        Set<String> zeroed = new TreeSet<>();
        Set<String> skipped = new TreeSet<>();
        for (String setting : settings) {
            if (setting.startsWith("uniform ")) {
                zeroed.add(setting.substring("uniform ".length()));
            } else if (setting.startsWith("!")) {
                skipped.add(setting.substring(1));
            } else {
                options.put(setting.substring(0, setting.indexOf('=')), setting.substring(setting.indexOf('=') + 1));
            }
        }
        return new Family(name, matches, options, zeroed, skipped, null, null);
    }

    private static Predicate<OptionSet> declares(String... names) {
        return options -> Arrays.stream(names).allMatch(name -> options.isToggle(name) || options.isChoice(name));
    }

    private static Predicate<OptionSet> toggle(String name) {
        return options -> options.isToggle(name);
    }

    /** A choice offering at least {@code values}. */
    private static Predicate<OptionSet> choice(String name, String... values) {
        return options -> {
            OptionSet.Declared<ShaderOption.Choice> declared = options.choices().get(name);
            return declared != null && declared.option().values().containsAll(List.of(values));
        };
    }
}
