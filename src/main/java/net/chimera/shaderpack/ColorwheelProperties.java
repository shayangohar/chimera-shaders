// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * colorwheel.properties, read as Colorwheel 1.3.3 reads it: preprocessed with the macros shaders.properties starts
 * from, not the defines that file adds. Its blend keys alone set Colorwheel programs' blending. Its oit switch asks
 * for see-through parts to blend in depth order; the other oit keys tell Colorwheel how to approximate that, where
 * Chimera draws them in it (DepthLayers).
 */
record ColorwheelProperties(Map<String, String> values, List<String> deviations) {
    static final String FILE = "colorwheel.properties";

    ColorwheelProperties {
        values = values == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(values));
        deviations = deviations == null ? List.of() : deviations.stream().distinct().sorted().toList();
    }

    static ColorwheelProperties empty() {
        return new ColorwheelProperties(Map.of(), List.of());
    }

    static ColorwheelProperties read(Path shadersDir, Map<String, String> macros) {
        Path file = shadersDir == null ? null : shadersDir.resolve(FILE);
        if (file == null || !Files.isRegularFile(file)) return empty();
        List<String> deviations = new ArrayList<>();
        Map<String, String> values;
        try {
            // ISO-8859-1 as in Iris's loadProperties, which Colorwheel calls
            PropertiesPreprocessor.Preprocessed text = PropertiesPreprocessor.preprocess(
                    Files.readString(file, StandardCharsets.ISO_8859_1), macros);
            if (text.failed() || text.open()) deviations.add("PREPROCESSOR_CONDITION_UNSUPPORTED:" + FILE);
            values = PropertiesPreprocessor.load(text.text());
        } catch (IOException | IllegalArgumentException e) {
            return new ColorwheelProperties(Map.of(), List.of("COLORWHEEL_PROPERTIES_MALFORMED"));
        }
        for (String key : values.keySet()) {
            if (key.equals("oit") || key.startsWith("oit.")) continue;
            if (!key.startsWith("blend.")) {
                deviations.add("COLORWHEEL_SETTING_NOT_APPLIED:" + key);
            } else if (!ColorwheelProgram.isColorwheel(key.split("\\.", -1)[1])) {
                // Colorwheel warns of an unknown program and skips the key
                deviations.add("BLEND_DIRECTIVE_MALFORMED:" + key);
            }
        }
        return new ColorwheelProperties(values, deviations);
    }

    /** Whether see-through parts of the level blend in depth order; off unless the pack asks, as in Colorwheel. */
    boolean depthOrder() {
        String own = values.get("oit.gbuffers");
        return Boolean.parseBoolean(own != null ? own : values.get("oit"));
    }

    /**
     * {@code program}'s blend: {@code blend.<program>} for every output, {@code blend.<program>.colortexN} (or
     * shadowcolorN for a shadow program) for one. Without the first a shadow program blends nothing and any other
     * blends as its material's transparency, as ClrwlProgramId's defaults have it.
     */
    PackBlendPlan blend(String program) {
        ColorwheelProgram colorwheel = ColorwheelProgram.forName(program);
        if (colorwheel == null) return PackBlendPlan.empty();
        String prefix = "blend." + program;
        String bufferPrefix = prefix + (colorwheel.shadow() ? ".shadowcolor" : ".colortex");
        PackBlendPlan.Mode mode = null;
        Map<Integer, PackBlendPlan.Mode> buffers = new TreeMap<>();
        List<String> deviations = new ArrayList<>();
        for (Map.Entry<String, String> entry : values.entrySet()) {
            String key = entry.getKey();
            if (!key.equals(prefix) && !key.startsWith(prefix + ".")) continue;
            PackBlendPlan.Mode parsed = PackBlendPlan.parse(entry.getValue());
            boolean buffer = key.startsWith(bufferPrefix) && key.substring(bufferPrefix.length()).matches("\\d+");
            if (parsed == null || !key.equals(prefix) && !buffer) {
                deviations.add("BLEND_DIRECTIVE_MALFORMED:" + key);
            } else if (buffer) {
                buffers.put(Integer.parseInt(key.substring(bufferPrefix.length())), parsed);
            } else {
                mode = parsed;
            }
        }
        if (mode != null || !buffers.isEmpty()) deviations.add("BLEND_DIRECTIVE_APPLIED:" + program);
        if (mode == null && colorwheel.shadow()) mode = PackBlendPlan.Mode.OFF;
        return new PackBlendPlan(mode, buffers, deviations);
    }
}
