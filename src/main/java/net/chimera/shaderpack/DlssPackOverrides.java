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
    private static final Pattern TEMPORAL_LABEL = Pattern.compile(
            "(?i)\\bTAAU?\\b|temporal[ -]?(anti|aa\\b|filter|upscal|reprojection)");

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
     * A family: what tells it apart, the option values it takes, the uniforms it zeroes, the programs it skips and,
     * when no setting turns its TAA fully off, what remains.
     */
    record Family(String name, Predicate<OptionSet> matches, Map<String, String> options, Set<String> zeroedUniforms,
                  Set<String> skippedPrograms, String remains) {
        Family remaining(String what) {
            return new Family(name, matches, options, zeroedUniforms, skippedPrograms, what);
        }
    }

    /**
     * A pack's overrides: its family and what they leave of its TAA, the option values set, what those options held
     * before, the custom uniforms read as zero, the programs skipped by name or folder/name, what remains of a
     * partial TAA, and an unknown pack's settings that read as TAA with their values.
     */
    public record Overrides(String family, TaaState state, Map<String, String> options, Map<String, String> previous,
                            Set<String> zeroedUniforms, Set<String> skippedPrograms, String remains,
                            Map<String, String> unknown) {
        public static final Overrides NONE = new Overrides("", TaaState.NONE, Map.of(), Map.of(), Set.of(), Set.of(),
                "", Map.of());

        public Overrides {
            options = Map.copyOf(options);
            previous = Map.copyOf(previous);
            zeroedUniforms = Set.copyOf(zeroedUniforms);
            skippedPrograms = Set.copyOf(skippedPrograms);
            unknown = Map.copyOf(unknown);
        }

        public boolean isEmpty() {
            return options.isEmpty() && zeroedUniforms.isEmpty() && skippedPrograms.isEmpty();
        }

        /** {@code TAA_DEFINE=0, uniform taaOffset=0, !world0/composite79}, or an unknown pack's TAA settings. */
        public String describe() {
            List<String> parts = new ArrayList<>();
            new TreeMap<>(options).forEach((name, value) -> parts.add(name + "=" + value));
            zeroedUniforms.stream().sorted().forEach(name -> parts.add("uniform " + name + "=0"));
            skippedPrograms.stream().sorted().forEach(name -> parts.add("!" + name));
            new TreeMap<>(unknown).forEach((name, value) -> parts.add(name + "=" + value));
            return String.join(", ", parts);
        }

        /** What DLSS did with {@code pack}'s own TAA, for the load log and a settings screen. */
        public String summary(String pack) {
            return switch (state) {
                case OFF -> pack + "'s own TAA is off (" + family + "): "
                        + (isEmpty() ? "already off in its settings" : describe());
                case PARTIAL -> pack + "'s own TAA is down as far as its settings go (" + family + "): " + describe()
                        + "; " + remains;
                case UNKNOWN -> pack + " has TAA settings Chimera has no rule for (" + describe()
                        + "); turn its TAA off in its settings while DLSS runs";
                case NONE -> pack + " has no TAA";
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
            // Kappa, Nostalgia and FastPBR always resolve through their TAAU: least history, no jitter in taaOffset
            family("Kappa", declares("taaEnabled", "ResolutionScale", "TAAU_FXAA_PostPass"), "ResolutionScale=1.0",
                    "TAAU_FXAA_PostPass=false", "taaBlendWeight=1.00", "taaAntiFlicker=0.0", "uniform taaOffset")
                    .remaining("its temporal upscaler always runs and still blends some history into fine detail"),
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
            return new Overrides(family.name(), family.remains() == null ? TaaState.OFF : TaaState.PARTIAL,
                    declared, Map.of(), family.zeroedUniforms(), family.skippedPrograms(),
                    family.remains() == null ? "" : family.remains(), Map.of());
        }
        Map<String, String> unknown = new TreeMap<>();
        temporalOptions(pack).forEach(name -> unknown.put(name, pack.values().effectiveText(name)));
        return unknown.isEmpty() ? Overrides.NONE : new Overrides("", TaaState.UNKNOWN, Map.of(), Map.of(), Set.of(),
                Set.of(), "", unknown);
    }

    /**
     * Sets {@code overrides} on {@code values} but for the names in {@code kept} and those already so, and returns
     * what it set with the values they replaced; an unknown pack's TAA settings take their values from {@code values}.
     */
    static Overrides apply(Overrides overrides, OptionValues values, Set<String> kept) {
        Map<String, String> set = new TreeMap<>();
        Map<String, String> previous = new TreeMap<>();
        overrides.options().forEach((name, value) -> {
            String current = values.effectiveText(name);
            if (kept.contains(name) || value.equals(current)) return;
            previous.put(name, current);
            set.put(name, value);
        });
        values.apply(set);
        Map<String, String> unknown = new TreeMap<>();
        overrides.unknown().keySet().forEach(name -> unknown.put(name, values.effectiveText(name)));
        return new Overrides(overrides.family(), overrides.state(), set, previous, overrides.zeroedUniforms(),
                overrides.skippedPrograms(), overrides.remains(), unknown);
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
            if (temporalName(name) || temporalLabel(language, "option." + name)) found.add(name);
        });
        pack.options().choices().forEach((name, declared) -> {
            if (temporalName(name) || temporalLabel(language, "option." + name) || declared.option().values()
                    .stream().anyMatch(value -> temporalLabel(language, "value." + name + "." + value))) {
                found.add(name);
            }
        });
        // a setting no screen shows keeps its default, which the player can't change
        if (!shown.isEmpty()) found.retainAll(shown);
        return found;
    }

    /**
     * A name with the word TAA or TAAU, or TEMPORAL with a filter's word: TEMPORAL_FILTER, but not TEMPORAL_AO or
     * the clouds' CLOUDS_TEMPORAL_UPSCALING.
     */
    static boolean temporalName(String name) {
        List<String> words = Arrays.stream(WORD_BREAK.split(name)).map(word -> word.toUpperCase(Locale.ROOT))
                .toList();
        return words.contains("TAA") || words.contains("TAAU") || words.contains("TEMPORAL")
                && words.stream().anyMatch(TEMPORAL_FILTER_WORDS::contains)
                && !words.contains("CLOUD") && !words.contains("CLOUDS");
    }

    private static boolean temporalLabel(PackLanguage language, String key) {
        return language.translate("en_us", key)
                .map(text -> TEMPORAL_LABEL.matcher(text.replaceAll("§.", "")).find()).orElse(false);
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
        return new Family(name, matches, options, zeroed, skipped, null);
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
