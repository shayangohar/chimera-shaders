// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import net.chimera.shaderpack.options.OptionSet;
import net.chimera.shaderpack.options.OptionValues;
import net.chimera.shaderpack.options.PackLanguage;
import net.chimera.shaderpack.options.ShaderOption;
import net.chimera.shaderpack.options.ShaderPackOptions;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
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
 * The option values that turn a pack's own TAA, jitter and render scale off while DLSS does that work. Option names
 * collide between packs, so a family is told apart by what it declares. Decided once per pack load and never written
 * to the player's option file. A pack no family covers has its TAA-like settings named for the player. Where the
 * switch also moves the pack's noise, it stays on and a staged copy has the TAA patched out; a pack lacking a value
 * or line that needs has it switched off.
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
     * {@code file} is pack-relative, as the option scan reads it, or {@link #EVERY_FILE} for each file holding the
     * anchor, of which there must be one.
     */
    public record SourcePatch(String file, String anchor, String replacement) {
        public static final String EVERY_FILE = "*";

        /** {@code text} patched, or null where the anchor isn't there exactly once. */
        String applyTo(String text) {
            int at = text == null ? -1 : text.indexOf(anchor);
            if (at < 0 || text.indexOf(anchor, at + 1) >= 0) return null;
            return text.substring(0, at) + replacement + text.substring(at + anchor.length());
        }

        /**
         * This patch in each file it edits, each applied over {@code texts} (sources by path, staged so far), or
         * none where a file it names lacks the line once.
         */
        List<SourcePatch> resolve(Map<String, String> texts, Set<String> files) {
            List<String> targets = !file.equals(EVERY_FILE) ? List.of(file) : files.stream().sorted()
                    .filter(path -> texts.get(path).contains(anchor)).toList();
            Map<String, String> results = new LinkedHashMap<>();
            for (String path : targets) {
                String result = applyTo(texts.get(path));
                if (result == null) return List.of();
                results.put(path, result);
            }
            texts.putAll(results);
            return results.keySet().stream().map(path -> new SourcePatch(path, anchor, replacement)).toList();
        }
    }

    /**
     * What a family prefers over its own values where the pack takes it: a switch that does more than TAA kept on,
     * with patches cutting its TAA. The optional patches, which keep a look as the family's own values left it, go
     * where they find their line. Otherwise the family's own values stand, losing {@code without}, or its remains.
     */
    record Preferred(Map<String, String> options, Set<String> zeroedUniforms, Set<String> skippedPrograms,
                     List<SourcePatch> patches, List<SourcePatch> optional, String without) {
        Preferred {
            options = Map.copyOf(options);
            zeroedUniforms = Set.copyOf(zeroedUniforms);
            skippedPrograms = Set.copyOf(skippedPrograms);
            patches = List.copyOf(patches);
            optional = List.copyOf(optional);
        }

        Preferred optionally(SourcePatch... with) {
            return new Preferred(options, zeroedUniforms, skippedPrograms, patches, List.of(with), without);
        }

        /** The patches each file takes, or why the pack can't take these. */
        record Fit(List<SourcePatch> patches, String misfit) {}

        /** How {@code pack}, under the family's {@code base} values, takes these. */
        Fit fit(ShaderPackOptions pack, Map<String, String> base) {
            for (Map.Entry<String, String> option : new TreeMap<>(options).entrySet()) {
                if (!offers(pack.options(), option.getKey(), option.getValue())) {
                    return new Fit(List.of(), "pack lacks " + option.getKey() + "=" + option.getValue());
                }
            }
            // a zeroed uniform is the family's jitter cut, so a pack without it keeps its jitter
            for (String uniform : new TreeSet<>(zeroedUniforms)) {
                if (!pack.customUniforms().contains(uniform)) {
                    return new Fit(List.of(), "pack lacks uniform " + uniform);
                }
            }
            // the text staging patches: the player's values with these on top
            OptionValues staged = pack.values().copy();
            staged.apply(base);
            staged.apply(options);
            Map<String, String> edited = pack.editedFiles(staged);
            Map<String, String> texts = new HashMap<>();
            for (String path : pack.sourceFiles()) {
                texts.put(path, edited.containsKey(path) ? edited.get(path) : pack.sourceText(path));
            }
            List<SourcePatch> taken = new ArrayList<>();
            for (SourcePatch patch : patches) {
                List<SourcePatch> resolved = patch.resolve(texts, pack.sourceFiles());
                if (resolved.isEmpty()) {
                    return new Fit(List.of(), patch.file().equals(SourcePatch.EVERY_FILE)
                            ? "no file holds the patched line once"
                            : patch.file() + " lacks the patched line");
                }
                taken.addAll(resolved);
            }
            optional.forEach(patch -> taken.addAll(patch.resolve(texts, pack.sourceFiles())));
            return new Fit(taken, null);
        }
    }

    /** A pack family; {@code remains} is what its values leave of its TAA, null when they turn it off. */
    record Family(String name, Predicate<OptionSet> matches, Map<String, String> options, Set<String> zeroedUniforms,
                  Set<String> skippedPrograms, String remains, Preferred preferred) {
        Family {
            // a fallback's warning says what it loses
            if (preferred != null && preferred.without() == null && remains == null) {
                throw new IllegalArgumentException(name + " prefers values without saying what falling back loses");
            }
        }

        Family remaining(String what) {
            return new Family(name, matches, options, zeroedUniforms, skippedPrograms, what, preferred);
        }

        Family preferring(Preferred with) {
            return new Family(name, matches, options, zeroedUniforms, skippedPrograms, remains, with);
        }
    }

    /**
     * A pack's overrides: its family, or the settings that turned an unknown pack's TAA off, and what they leave of
     * its TAA; the option values DLSS holds, those values as the settings screen shows them (a switch kept on reads
     * as off), what those it changed held before, the custom uniforms read as zero, the programs skipped by name or
     * folder/name, what remains of a partial TAA, why the family's preferred values didn't fit and what that costs,
     * an unknown pack's settings that read as TAA with their values, and the patches its files take.
     */
    public record Overrides(String family, TaaState state, Map<String, String> options, Map<String, String> shown,
                            Map<String, String> previous, Set<String> zeroedUniforms, Set<String> skippedPrograms,
                            String remains, String lost, Map<String, String> unknown, List<SourcePatch> patches) {
        public static final Overrides NONE = new Overrides("", TaaState.NONE, Map.of(), Map.of(), Map.of(), Set.of(),
                Set.of(), "", "", Map.of(), List.of());

        public Overrides {
            options = Map.copyOf(options);
            shown = Map.copyOf(shown);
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
            patches.stream().map(SourcePatch::file).distinct().sorted().forEach(file -> parts.add("patch " + file));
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

    private static final String STILL_NOISE = "noise freezes";
    private static final String ZEROED_EIGHT = "vec2(0.0), vec2(0.0), vec2(0.0), vec2(0.0), vec2(0.0), vec2(0.0), "
            + "vec2(0.0), vec2(0.0)";
    private static final String BLISS_FIRST_OFFSET = "\n    vec2( 1.0, -3.0)/8.0,";
    /** Chocapic13's jitter table, which Sildurs copies into each file and Bliss into a few. */
    private static final SourcePatch CHOCAPIC_JITTER_TABLES = patch(SourcePatch.EVERY_FILE,
            "const vec2[8] offsets = vec2[8](vec2(1./8.,-3./8.),", "const vec2[8] offsets = vec2[8](" + ZEROED_EIGHT
                    + "); const vec2[8] packJitterOffsets = vec2[8](vec2(1./8.,-3./8.),");

    // first match wins, so a family that shares names with a later one comes first; read from each pack's source.
    // DLSS averages the noise a kept switch moves, as its TAA would; a cut call leaves an empty statement
    static final List<Family> FAMILIES = List.of(
            // its define also picks its finer shadow filter, and doubles its sharpening, held at its off strength
            family("Complementary", choice("TAA_DEFINE", "-1", "0", "1"), "TAA_DEFINE=0")
                    .preferring(preferred(STILL_NOISE + " and shadows use the Low filter",
                            List.of("TAA_DEFINE=1", "TAA_JITTER=0"),
                            patch("/program/composite6.glsl", "DoTAA(color, temp, z1);", ";"))
                            .optionally(patch("/program/final.glsl", "float sharpenMult = IMAGE_SHARPENING;",
                                    "float sharpenMult = IMAGE_SHARPENING * 0.5;"))),
            // Rethinking Voxels, Spooklementary and Fantasy Reimagined, where TAA_MODE 0 is off; at 2 its FXAA runs as
            // with it off
            family("Complementary r4", declares("TAA_MOVEMENT_IMPROVEMENT_FILTER").and(choice("TAA_MODE", "0", "1",
                    "2")), "TAA_MODE=0")
                    .preferring(preferred(STILL_NOISE, List.of("TAA_MODE=2"),
                            patch("/lib/antialiasing/jitter.glsl", "return coord + offset;", "return coord;"),
                            patch("/program/composite6.glsl", "DoTAA(color, temp, z1);", ";"))
                            .optionally(patch("/program/final.glsl", "float sharpenMult = IMAGE_SHARPENING;",
                                    "float sharpenMult = IMAGE_SHARPENING * 0.5;"))),
            // BSL's TAA_MODE picks a mode; its auto sharpening, which needs TAA, stays off
            family("BSL", declares("TAA_SELECTIVE").and(choice("TAA_MODE", "0", "1")).and(toggle("TAA")),
                    "TAA=false")
                    .preferring(preferred(STILL_NOISE, List.of("TAA=true", "TAA_MODE=0"),
                            patch("/lib/util/jitter.glsl", "return coord + offset;", "return coord;"),
                            patch("/program/composite7.glsl", "prev = TemporalAA(color, prev.r);", ";"))
                            .optionally(patch("/lib/settings.glsl",
                                    "#if SHARPEN > 0 || (SHARPEN == -1 && defined FXAA && defined TAA)",
                                    "#if SHARPEN > 0"))),
            family("Alpha Piscium", declares("SETTING_TAA", "SETTING_TAA_JITTER"), "SETTING_TAA=false",
                    "SETTING_TAA_JITTER=false"),
            family("Noble", declares("RENDER_SCALE_OPTION").and(choice("TAA", "0", "1")), "TAA=0",
                    "RENDER_SCALE_OPTION=100"),
            // Kappa, Nostalgia and FastPBR always resolve through their TAAU: least history, no jitter in taaOffset;
            // the patch reads the frame's own pixel, as the unjittered two-tap resample lands some rows and columns
            // on their neighbour, and returns before the history, leaving the tonemap and exposure the pass also writes
            family("Kappa", declares("taaEnabled", "ResolutionScale", "TAAU_FXAA_PostPass"), "ResolutionScale=1.0",
                    "TAAU_FXAA_PostPass=false", "taaBlendWeight=1.00", "taaAntiFlicker=0.0", "uniform taaOffset")
                    .remaining("its TAAU still blends history into fine detail")
                    .preferring(preferred(null, List.of(), patch("/program/post/temporal.fsh",
                            "vec4 SceneColor = TextureLanczosTonemapped(colortex0, AdjustedUV, Exposure);",
                            "vec4 SceneColor = vec4(InverseReinhard(saturate(texelFetch(colortex0,"
                                    + " ivec2(uv * viewSize), 0).rgb)) / Exposure, 1.0); return SceneColor.rgb;"))),
            family("Vanilla Plus", toggle("taaEnabled"), "taaEnabled=false")
                    .preferring(preferred(STILL_NOISE, List.of("taaEnabled=true", "uniform taaOffset"),
                            patch("/program/post/temporal.fsh", "sceneColor  = applyTAA(depth, sceneColor);", ";"))),
            family("Photon", declares("TAAU", "TAAU_RENDER_SCALE").and(toggle("TAA")), "TAA=false", "TAAU=false"),
            // its local tables jitter the End's weather and a resource pack's sky, and undo the jitter in its solids,
            // so a version they don't match keeps the switch off
            family("Bliss", declares("TAA_UPSCALING").and(toggle("TAA")), "TAA=false", "TAA_UPSCALING=false")
                    .preferring(preferred(STILL_NOISE, List.of("TAA=true"),
                            // a commented-out table shares its first line
                            patch("/lib/TAA_jitter.glsl", "const vec2[8] offsets = vec2[8](" + BLISS_FIRST_OFFSET,
                                    "const vec2[8] offsets = vec2[8](" + ZEROED_EIGHT
                                            + "); const vec2[8] packJitterOffsets = vec2[8](" + BLISS_FIRST_OFFSET),
                            patch("/dimensions/composite5.fsh", "vec3 finalResult = invTonemap(mix(tonemap("
                                    + "clampedframeHistory), tonemap(currentFrame), blendingFactor));",
                                    "vec3 finalResult = currentFrame;"),
                            CHOCAPIC_JITTER_TABLES)),
            // 1 still blends history; it jitters only the sky, through taaOffset, and its selective TAA runs FXAA
            // on entities
            family("MakeUp", choice("AA_TYPE", "0", "1", "2", "3").and(declares("SELECTIVE_TAA_V2")), "AA_TYPE=0")
                    .preferring(preferred(STILL_NOISE, List.of("AA_TYPE=1", "SELECTIVE_TAA_V2=false",
                                    "uniform taaOffset"),
                            patch("/common/composite2_fragment.glsl",
                                    "blockColor = fastTaaDepth(blockColor, texcoordPast);", ";"),
                            patch("/common/composite2_fragment.glsl",
                                    "blockColor.rgb = fastTaa(blockColor.rgb, texcoordPast);", ";"))),
            family("E-LITE", choice("AA_TYPE", "0", "1", "2", "3").and(declares("SELECTIVE_TAA")), "AA_TYPE=0")
                    .preferring(preferred(STILL_NOISE, List.of("AA_TYPE=1", "SELECTIVE_TAA=false"),
                            patch("/common/composite2_fragment.glsl",
                                    "block_color = fast_taa_depth(block_color, texcoord_past);", ";"),
                            patch("/common/composite2_fragment.glsl",
                                    "block_color.rgb = fast_taa(block_color.rgb, texcoord_past);", ";"))),
            // 2 is its TAA without FXAA
            family("AstraLex", choice("AA", "0", "1", "2", "3", "4", "5").and(declares("TAA_VERSION_1")), "AA=0")
                    .preferring(preferred(STILL_NOISE, List.of("AA=2"),
                            patch("/lib/util/jitter.glsl", "return coord + offset;", "return coord;"),
                            patch("/program/composite13.glsl", "TAA(color, temp);", ";"))),
            family("Lux", choice("AA", "0", "1", "2"), "AA=0")
                    .preferring(preferred(STILL_NOISE, List.of("AA=2"),
                            patch("/lib/vertex/jitter.glsl", "return coord + offset;", "return coord;"),
                            patch("/lib/antialiasing/taa.glsl",
                                    "color = YCgCoToRGB * mix(retColor, tempColor, blendFactor);", ";"))),
            // 3 is its unjittered TAA, with an FXAA pass 2 leaves off
            family("Super Duper Vanilla", choice("ANTI_ALIASING", "0", "1", "2", "3"), "ANTI_ALIASING=0")
                    .preferring(preferred(STILL_NOISE, List.of("ANTI_ALIASING=3", "SHARPEN_FILTER=false",
                                    "!world-4/composite5", "!world-3/composite5", "!world-2/composite5",
                                    "!world-1/composite5", "!world0/composite5", "!world1/composite5",
                                    "!world999/composite5"),
                            patch("/main/composite4.glsl", "sceneColOut = textureTAA(ivec2(gl_FragCoord.xy));",
                                    "sceneColOut = texelFetch(colortex0, ivec2(gl_FragCoord.xy), 0).rgb;"))),
            // TAA_ENABLED alone leaves an unjittered temporal filter
            family("I Like Vanilla", choice("TEMPORAL_FILTER_ENABLED", "0", "1", "2").and(choice("TAA_ENABLED", "0",
                    "1")), "TEMPORAL_FILTER_ENABLED=0", "TAA_ENABLED=0")
                    .preferring(preferred(STILL_NOISE, List.of("TEMPORAL_FILTER_ENABLED=1"),
                            patch("/program/composite5.glsl", "if (doTF) doTemporalFilter(color, depth, prevCoord);",
                                    ";"))),
            // 1 is its unjittered TAA
            family("Mellow", choice("TAA_MODE", "0", "1", "2", "3", "4").and(declares("TAA_OFFCENTER_REJECTION")),
                    "TAA_MODE=0")
                    .preferring(preferred(STILL_NOISE, List.of("TAA_MODE=1"),
                            patch("/program/composite8.fsh",
                                    "TaaData.rgb = TAA(Color.rgb, vec3(texcoord, Depth), PrevCoord, IsDH);",
                                    "TaaData.rgb = Color.rgb;"))),
            family("Pixel Perfect", choice("TAA_MODE", "0", "1", "2").and(declares("TAA_HYBRID_TONEMAP")),
                    "TAA_MODE=0"),
            // AA_MODE 0 still runs the temporal pass
            family("Reverie", choice("AA_MODE", "0", "1", "2").and(toggle("DEBUG_DISABLE_TEMPORAL")), "AA_MODE=0",
                    "DEBUG_DISABLE_TEMPORAL=true"),
            family("Shrimple", toggle("EFFECT_TAA_ENABLED"), "EFFECT_TAA_ENABLED=false")
                    .preferring(preferred(STILL_NOISE, List.of("EFFECT_TAA_ENABLED=true"),
                            patch("/lib/effects/taa_jitter.glsl",
                                    "return (taa_offsets[frameOffset % EFFECT_TAA_MAX_FRAMES] - 0.5) * pixelSize;",
                                    "return vec2(0.0);"),
                            patch("/program/composite_taa.fsh", "vec4 colorFinal = ApplyTAA(texcoord);",
                                    "vec4 colorFinal = vec4(textureLod(BUFFER_FINAL, texcoord, 0).rgb, 1.0);"))),
            family("Escheridia", choice("TEMPORAL_REPROJECTION", "0", "1"), "TEMPORAL_REPROJECTION=0"),
            // Spring's TAA always blends; a whole blend factor, past its list, keeps the current frame alone
            family("Spring", declares("TAA_JITTER_AMOUNT", "TAA_CUSTOM_BLEND_FACTOR", "TAA_BLEND_FACTOR"),
                    "TAA_JITTER_AMOUNT=0.0", "TAA_CUSTOM_BLEND_FACTOR=true", "TAA_BLEND_FACTOR=1.0"),
            // Glimmer's switch names a composite89 it doesn't have, so its filter always runs
            family("Glimmer", declares("TEMPORAL_FILTER", "TAA_GLSL"), "!composite79", "!world0/composite79",
                    "!world1/composite79", "!world-1/composite79"),
            family("Visual Vibrance", declares("TEMPORAL_FILTER", "SSR_JITTER"), "TEMPORAL_FILTER=false"),
            family("Solas", choice("SOLAS_BY_SEPTONIOUS", "1").and(toggle("TAA")), "TAA=false")
                    .preferring(preferred(STILL_NOISE, List.of("TAA=true"),
                            patch("/lib/antialiasing/jitter.glsl", "return coord + offset;", "return coord;"),
                            patch("/programs/composite15.glsl",
                                    "previousColor = TemporalAA(color, previousColor.r, z1);", ";"))),
            // its sharpening, which needs TAA, stays off
            family("Insanity", declares("SPIDER_STRENGTH", "ENDERMEN_STRENGTH").and(toggle("TAA")), "TAA=false")
                    .preferring(preferred(STILL_NOISE, List.of("TAA=true"),
                            patch("/lib/util/jitter.glsl", "return coord + offset;", "return coord;"),
                            patch("/lib/antialiasing/taa.glsl", "color = mix(color, tempColor, blendFactor);", ";"))
                            .optionally(patch("/program/final.glsl", "SharpenFilter(color, newTexCoord);", ";"))),
            // its jitter is all taaOffset; at none, its Lanczos resample of the frame is the pixel itself; its
            // sharpening, which needs TAA, stays off
            family("DrDestens", declares("TAA_BLEND", "TAA_SHARPENING_AMOUNT").and(toggle("TAA")), "TAA=false")
                    .preferring(preferred(STILL_NOISE, List.of("TAA=true", "uniform taaOffset"),
                            patch("/composite4.fsh",
                                    "vec3 color    = max(mix(sourceColor, historyColor, historyWeight), 0.0);",
                                    "vec3 color    = max(sourceColor, 0.0);"))
                            .optionally(patch("/final.fsh",
                                    "vec3  color = sharpen(getSharpenData(coord), getAlbedo(coord), sharpen_amount);",
                                    "vec3  color = getAlbedo(coord);"))),
            // each program carries its own jitter table; the TAA pass also sharpens
            family("Sildurs", declares("TAA_sharpness").and(toggle("TAA")), "TAA=false")
                    .preferring(preferred(STILL_NOISE, List.of("TAA=true"), CHOCAPIC_JITTER_TABLES,
                            patch(SourcePatch.EVERY_FILE, "buffer7.rgb = funTAA(sky);", ";"))),
            // its jitter is all in its taaOffset uniforms
            family("Sundial", declares("TAA_HISTORY_WEIGHT", "TAA_HISTORY_CLIP_VARIANCE").and(toggle("TAA")),
                    "TAA=false")
                    .preferring(preferred(STILL_NOISE, List.of("TAA=true", "uniform taaOffset",
                                    "uniform prevTaaOffset"),
                            patch("/programs/composite/Composite9.frag", "solidColor = temporalAntiAliasing("
                                    + "texcoord, texel, velocity.st, solidColor, velocity.w);", ";"))),
            // with no jitter, its Catmull-Rom resample of the frame is the pixel itself
            family("Exposa", declares("TAAMixBlendFac", "catmullRomTAAFiltering").and(toggle("TAA")), "TAA=false")
                    .preferring(preferred(STILL_NOISE, List.of("TAA=true"),
                            patch("/lib/taajitter.glsl", "vec2 jitter[8] = vec2[8](vec2( 0.125,-0.375),",
                                    "vec2 jitter[8] = vec2[8](" + ZEROED_EIGHT + "); vec2 packJitter[8] = vec2[8]("
                                            + "vec2( 0.125,-0.375),"),
                            patch("/prog/taa.glsl", "color = mix(color,tempColor,factor);", ";"))),
            // Bloop, Auroras and packs like them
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
        for (Family family : FAMILIES) {
            if (family.matches().test(pack.options())) return forFamily(family, pack);
        }
        Map<String, String> unknown = new TreeMap<>();
        temporalOptions(pack).forEach(name -> unknown.put(name, pack.values().effectiveText(name)));
        return unknown.isEmpty() ? Overrides.NONE : new Overrides("", TaaState.UNKNOWN, Map.of(), Map.of(), Map.of(),
                Set.of(), Set.of(), "", "", unknown, List.of());
    }

    /** {@code family}'s overrides for the names {@code pack} declares, with what it prefers where they fit. */
    private static Overrides forFamily(Family family, ShaderPackOptions pack) {
        Map<String, String> declared = new LinkedHashMap<>();
        family.options().forEach((name, value) -> {
            if (pack.options().isToggle(name) || pack.options().isChoice(name)) declared.put(name, value);
        });
        Preferred preferred = family.preferred();
        Preferred.Fit fit = preferred == null ? null : preferred.fit(pack, declared);
        boolean taken = fit != null && fit.misfit() == null;
        Map<String, String> held = new LinkedHashMap<>(declared);
        Set<String> zeroed = new TreeSet<>(family.zeroedUniforms());
        Set<String> skipped = new TreeSet<>(family.skippedPrograms());
        // the screen shows the family's own value of a switch the preferred values keep on
        Map<String, String> shown = new LinkedHashMap<>();
        if (taken) {
            held.putAll(preferred.options());
            shown.putAll(preferred.options());
            zeroed.addAll(preferred.zeroedUniforms());
            skipped.addAll(preferred.skippedPrograms());
        }
        shown.putAll(declared);
        boolean off = family.remains() == null || taken;
        String lost = fit == null || taken ? "" : fit.misfit() + ", so "
                + (preferred.without() == null ? family.remains() : preferred.without());
        return new Overrides(family.name(), off ? TaaState.OFF : TaaState.PARTIAL, held, shown, Map.of(), zeroed,
                skipped, off ? "" : family.remains(), lost, Map.of(), taken ? fit.patches() : List.of());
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
                // a preferred switch kept at the family's own value is off as well
                if (!value.equals(current) && !current.equals(overrides.shown().get(name))) keptOn.add(name);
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
        Map<String, String> shown = new TreeMap<>(overrides.shown());
        shown.keySet().retainAll(set.keySet());
        return new Overrides(family, state, set, shown, previous, overrides.zeroedUniforms(),
                overrides.skippedPrograms(), remains, overrides.lost(), unknown, overrides.patches());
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
        Settings parsed = Settings.of(List.of(settings));
        return new Family(name, matches, parsed.options(), parsed.zeroed(), parsed.skipped(), null, null);
    }

    /** What a family prefers, from settings as {@link #family} reads them, with the patches that go with them. */
    private static Preferred preferred(String without, List<String> settings, SourcePatch... patches) {
        Settings parsed = Settings.of(settings);
        return new Preferred(parsed.options(), parsed.zeroed(), parsed.skipped(), List.of(patches), List.of(),
                without);
    }

    private record Settings(Map<String, String> options, Set<String> zeroed, Set<String> skipped) {
        static Settings of(List<String> settings) {
            Settings parsed = new Settings(new LinkedHashMap<>(), new TreeSet<>(), new TreeSet<>());
            for (String setting : settings) {
                if (setting.startsWith("uniform ")) {
                    parsed.zeroed().add(setting.substring("uniform ".length()));
                } else if (setting.startsWith("!")) {
                    parsed.skipped().add(setting.substring(1));
                } else {
                    parsed.options().put(setting.substring(0, setting.indexOf('=')),
                            setting.substring(setting.indexOf('=') + 1));
                }
            }
            return parsed;
        }
    }

    private static SourcePatch patch(String file, String anchor, String replacement) {
        return new SourcePatch(file, anchor, replacement);
    }

    /** Whether the pack declares {@code name} and, for a choice, lists {@code value}. */
    private static boolean offers(OptionSet options, String name, String value) {
        if (options.isToggle(name)) return value.equals("true") || value.equals("false");
        OptionSet.Declared<ShaderOption.Choice> declared = options.choices().get(name);
        return declared != null && declared.option().values().contains(value);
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
