// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * A token-safe normalisation of legacy GLSL, shared by planning and conversion, on macro-expanded input. The
 * compatibility built-ins Vulkan lacks become what Iris makes of them, and source written for an older #version
 * is adjusted for the #version 460 Chimera compiles at.
 */
final class LegacyShaderNormalizer {
    /** Iris's name for the legacy built-in fog distance varying. */
    static final String FOG_FRAG_COORD = "iris_FogFragCoord";
    /** Iris's name for a fragment's gl_Color, zero behind a pack's vertex stage (PackProgram.DEFAULT_VERTEX). */
    static final String FRAGMENT_COLOR = "irs_Color";

    /** No vertex format carries a texture coordinate past the lightmap's. */
    private static final String UNBOUND_TEX_COORD = "vec4(0.0, 0.0, 0.0, 1.0)";
    /**
     * The built-ins a stage reads as an expression. gl_MultiTexCoord3 is not among them: Iris reads it as
     * mc_midTexCoord, but declares that with the attribute keyword, which NVIDIA's core profile rejects.
     */
    private static final Map<String, String> EXPRESSIONS = Map.of(
            "gl_ModelViewMatrixInverse", "inverse(gl_ModelViewMatrix)",
            "gl_ProjectionMatrixInverse", "inverse(gl_ProjectionMatrix)",
            "gl_MultiTexCoord4", UNBOUND_TEX_COORD, "gl_MultiTexCoord5", UNBOUND_TEX_COORD,
            "gl_MultiTexCoord6", UNBOUND_TEX_COORD, "gl_MultiTexCoord7", UNBOUND_TEX_COORD);
    /** The colours only the vertex stage reads: Iris passes none on, and GL uses the back ones only when two-sided. */
    private static final Set<String> VERTEX_COLORS = Set.of("gl_FrontColor", "gl_BackColor", "gl_BackSecondaryColor");

    record Result(String source, List<String> deviations, boolean successful) {
        Result {
            deviations = deviations == null
                    ? List.of() : deviations.stream().distinct().sorted().toList();
        }
    }

    private LegacyShaderNormalizer() {}

    /**
     * Built-in functions GLSL added after 1.20, each with its version. A pack written for an earlier version may
     * define its own, which #version 460 rejects, so the pack's copy is renamed.
     */
    private static final Map<String, Integer> LATE_BUILTINS = lateBuiltins();

    /**
     * Keywords GLSL 4.x added, each with its version. Below it a pack may use the word as a name, which #version
     * 460 reserves, so that name is renamed; a use as a keyword stays ({@link #usedAsName}).
     */
    private static final Map<String, Integer> LATE_KEYWORDS = Map.of("sample", 400, "patch", 400,
            "precise", 400, "coherent", 420, "restrict", 420, "readonly", 420, "writeonly", 420,
            "atomic_uint", 420, "buffer", 430, "shared", 430);
    /** A whole number with a float's suffix, as in {@code 16f}. */
    private static final Pattern POINTLESS_FLOAT = Pattern.compile("^(\\d+)[fF]$");
    /** Interface types whose {@code T(0)} constructor is zero: scalars, vectors and matrices. */
    private static final Pattern ZEROABLE_TYPE = Pattern.compile(
            "(?:float|double|int|uint|bool|[biud]?vec[234]|d?mat[234](?:x[234])?)");
    /** The rest of the #version line after its last token, through its line break. */
    private static final Pattern REST_OF_LINE = Pattern.compile("[^\\r\\n]*(?:\\r?\\n|$)", Pattern.MULTILINE);

    /** The first {@code #version} directive, or null without one. */
    private static GlslTree.Directive versionDirective(GlslTree tree) {
        for (GlslTree.External external : tree.externals()) {
            if (!(external instanceof GlslTree.Directive directive)) continue;
            int keyword = GlslLexer.nextSignificant(tree.tokens(), directive.range().start());
            if (keyword >= 0 && keyword < directive.range().end() && tree.text(keyword).equalsIgnoreCase("version")) {
                return directive;
            }
        }
        return null;
    }

    /** The authored #version; GLSL treats a source without one as 110. */
    private static int authoredVersion(GlslTree tree) {
        GlslTree.Directive version = versionDirective(tree);
        int keyword = version == null ? -1 : GlslLexer.nextSignificant(tree.tokens(), version.range().start());
        int number = keyword < 0 ? -1 : GlslLexer.nextSignificant(tree.tokens(), keyword);
        return number >= 0 && number < version.range().end() && tree.text(number).matches("\\d+")
                ? Integer.parseInt(tree.text(number)) : 110;
    }

    /**
     * Trims the trailing backslash of each line comment below 4.20, which added line continuation; at #version
     * 460 the comment would swallow the next line of live code.
     */
    private static void endLineCommentsAtTheirLine(List<GlslLexer.Token> tokens, int version) {
        if (version >= 420) return;
        for (int index = 0; index < tokens.size(); index++) {
            GlslLexer.Token token = tokens.get(index);
            if (token.kind() == GlslLexer.Kind.TRIVIA && token.text().startsWith("//")
                    && token.text().stripTrailing().endsWith("\\")) {
                tokens.set(index, new GlslLexer.Token(GlslLexer.Kind.TRIVIA,
                        token.text().replaceAll("[\\\\\\s]+$", "")));
            }
        }
    }

    private static Map<String, Integer> lateBuiltins() {
        Map<String, Integer> versions = new HashMap<>();
        for (String name : List.of("sinh", "cosh", "tanh", "asinh", "acosh", "atanh", "trunc", "round",
                "roundEven", "modf", "isnan", "isinf")) versions.put(name, 130);
        versions.put("inverse", 140);
        versions.put("determinant", 150);
        for (String name : List.of("floatBitsToInt", "floatBitsToUint", "intBitsToFloat", "uintBitsToFloat")) {
            versions.put(name, 330);
        }
        for (String name : List.of("fma", "frexp", "ldexp", "packUnorm2x16", "unpackUnorm2x16", "packUnorm4x8",
                "unpackUnorm4x8", "packSnorm4x8", "unpackSnorm4x8", "bitfieldExtract", "bitfieldInsert",
                "bitfieldReverse", "bitCount", "findLSB", "findMSB")) versions.put(name, 400);
        for (String name : List.of("packSnorm2x16", "unpackSnorm2x16", "packHalf2x16", "unpackHalf2x16")) {
            versions.put(name, 420);
        }
        // extension built-ins: GL declares them only when the source enables their extension, glslang always
        for (String name : List.of("packFloat2x16", "unpackFloat2x16", "packInt2x16", "unpackInt2x16",
                "packUint2x16", "unpackUint2x16", "packInt4x16", "unpackInt4x16", "packUint4x16", "unpackUint4x16",
                "packInt2x32", "unpackInt2x32", "packUint2x32", "unpackUint2x32", "float16BitsToInt16",
                "float16BitsToUint16", "int16BitsToFloat16", "uint16BitsToFloat16", "min3", "max3", "mid3")) {
            versions.put(name, Integer.MAX_VALUE);
        }
        return Map.copyOf(versions);
    }

    /** Legacy functions whose names Vulkan GLSL gives a type. */
    private static final Set<String> TYPE_NAMED_BUILTINS = Set.of("texture1D", "texture2D", "texture3D", "textureCube");

    /**
     * Renames every use of a late built-in the pack defines as its own function below that built-in's version, and of
     * a function named like a type. GL still has the built-in of such a name, so a call with another number of
     * arguments stays.
     */
    private static void renameLateBuiltinDefinitions(GlslTree tree, List<GlslLexer.Token> tokens, int version) {
        Set<String> defined = new HashSet<>();
        Set<String> overloads = new HashSet<>();
        for (GlslTree.External external : tree.externals()) {
            if (!(external instanceof GlslTree.Function function)) continue;
            String name = tree.text(function.name());
            if (version < LATE_BUILTINS.getOrDefault(name, 0)) defined.add(name);
            if (TYPE_NAMED_BUILTINS.contains(name)) overloads.add(name + function.parameters().size());
        }
        for (int index = 0; index < tokens.size(); index++) {
            GlslLexer.Token token = tokens.get(index);
            if (token.kind() == GlslLexer.Kind.IDENTIFIER && (defined.contains(token.text())
                    || TYPE_NAMED_BUILTINS.contains(token.text())
                    && overloads.contains(token.text() + argumentCount(tokens, index)))) {
                tokens.set(index, new GlslLexer.Token(GlslLexer.Kind.IDENTIFIER, "chimera_" + token.text()));
            }
        }
    }

    /** How many arguments follow the name at {@code index}, or parameters where it is defined; -1 for no call. */
    private static int argumentCount(List<GlslLexer.Token> tokens, int index) {
        int open = GlslLexer.nextSignificant(tokens, index);
        int close = open < 0 || !tokens.get(open).symbol("(") ? -1 : GlslLexer.matching(tokens, open, "(", ")");
        return close < 0 ? -1 : GlslTokenRewriter.argumentRanges(tokens, open + 1, close).size();
    }

    /** Renames each use as a name of a {@link #LATE_KEYWORDS} word the authored version leaves free. */
    private static void renameLateKeywords(List<GlslLexer.Token> tokens, int version) {
        for (int index = 0; index < tokens.size(); index++) {
            GlslLexer.Token token = tokens.get(index);
            if (token.kind() == GlslLexer.Kind.IDENTIFIER && version < LATE_KEYWORDS.getOrDefault(token.text(), 0)
                    && usedAsName(tokens, index)) {
                tokens.set(index, new GlslLexer.Token(GlslLexer.Kind.IDENTIFIER, "chimera_" + token.text()));
            }
        }
    }

    /**
     * Whether a word stands as a name: a symbol follows it ({@code sample = }, {@code sample;},
     * {@code sample.rgb}, {@code f(sample)}). A keyword is followed by a word ({@code sample in},
     * {@code buffer Block}, {@code restrict writeonly uniform}), apart from a struct or block
     * brace and the default-layout declaration {@code layout(std430) buffer;}.
     */
    private static boolean usedAsName(List<GlslLexer.Token> tokens, int index) {
        int next = GlslLexer.nextSignificant(tokens, index);
        if (next < 0 || tokens.get(next).kind() != GlslLexer.Kind.SYMBOL || tokens.get(next).symbol("{")) return false;
        int previous = GlslLexer.previousSignificant(tokens, index);
        return !(tokens.get(next).symbol(";") && previous >= 0 && tokens.get(previous).symbol(")"));
    }

    static Result normalize(String source, boolean vertexStage) {
        return normalize(source, vertexStage, false);
    }

    /** A compute stage's normalisation, without varyings; Iris runs CommonTransformer on computes too. */
    static Result normalizeCompute(String source) {
        return normalize(source, false, true);
    }

    private static Result normalize(String source, boolean vertexStage, boolean compute) {
        if (source == null) {
            return new Result(null, List.of(), false);
        }
        try {
            GlslTree split = GlslTree.parse(source);
            List<GlslLexer.Token> tokens = new ArrayList<>(split.tokens());
            int version = authoredVersion(split);
            renameLateBuiltinDefinitions(split, tokens, version);
            renameLateKeywords(tokens, version);
            endLineCommentsAtTheirLine(tokens, version);
            giveFloatsTheirPoint(tokens);
            attributesAsVaryings(tokens, vertexStage);
            Map<String, String> required = new TreeMap<>();
            String unsupportedField = rewriteFogFields(tokens, required);
            if (unsupportedField != null) {
                return unsupported(unsupportedField);
            }
            boolean fogFragCoord = !compute && renameFogFragCoord(tokens);
            Set<String> privateGlobals = new TreeSet<>();
            Set<String> varyings = compute ? Set.of() : renameStageBuiltins(split, tokens, vertexStage, privateGlobals);

            String normalized = withExpressions(GlslLexer.render(tokens));
            if (!varyings.isEmpty() || !privateGlobals.isEmpty()) {
                StringBuilder declarations = new StringBuilder();
                varyings.forEach(name -> declarations.append("varying vec4 ").append(name).append(";\n"));
                privateGlobals.forEach(name -> declarations.append("vec4 ").append(name).append(";\n"));
                normalized = insertDeclarations(normalized, declarations.toString());
            }
            if (vertexStage) {
                normalized = zeroReferencedOutputs(normalized);
            }
            List<String> missing = new ArrayList<>();
            GlslTree normalizedTree = GlslTree.parse(normalized);
            for (Map.Entry<String, String> uniform : required.entrySet()) {
                if (declaredUniformType(normalizedTree, uniform.getKey()) == null) {
                    missing.add("uniform " + uniform.getValue() + " " + uniform.getKey() + ";");
                }
            }
            missing.addAll(GlslScalarReductions.overloads(split));
            if (fogFragCoord) {
                // an ordinary varying as in Iris's CommonTransformer, zeroed first in the vertex stage
                missing.add("varying float " + FOG_FRAG_COORD + ";");
                if (vertexStage) {
                    normalized = GlslTokenRewriter.prependMainPrologue(normalized, FOG_FRAG_COORD + " = 0.0;");
                }
            }
            if (!missing.isEmpty()) {
                normalized = insertDeclarations(normalized, String.join("\n", missing) + "\n");
            }
            return new Result(normalized, List.of(), true);
        } catch (RuntimeException failure) {
            String reason = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
            return new Result(null, List.of("SOURCE_NORMALIZATION_FAILED:" + reason), false);
        }
    }

    /** GLSL has no literal such as {@code 16f}; Iris takes one and prints it as {@code 16.0f}. */
    private static void giveFloatsTheirPoint(List<GlslLexer.Token> tokens) {
        tokens.replaceAll(token -> token.kind() != GlslLexer.Kind.NUMBER ? token : new GlslLexer.Token(token.kind(),
                POINTLESS_FLOAT.matcher(token.text()).replaceFirst("$1.0")));
    }

    /** A file two stages share may declare its attributes for both; past the vertex stage Iris reads varyings. */
    private static void attributesAsVaryings(List<GlslLexer.Token> tokens, boolean vertexStage) {
        if (vertexStage) return;
        tokens.replaceAll(token -> token.identifier("attribute")
                ? new GlslLexer.Token(GlslLexer.Kind.IDENTIFIER, "varying") : token);
    }

    /**
     * Rewrites each {@code gl_Fog.<field>} to the iris_Fog uniform it reads and records the uniforms
     * the rewrites read. Returns the first field it cannot serve, or null when it serves them all.
     */
    private static String rewriteFogFields(List<GlslLexer.Token> tokens, Map<String, String> required) {
        for (int index = 0; index < tokens.size(); index++) {
            if (!tokens.get(index).identifier("gl_Fog")) {
                continue;
            }
            int dot = GlslLexer.nextSignificant(tokens, index);
            int field = dot < 0 ? -1 : GlslLexer.nextSignificant(tokens, dot);
            if (dot < 0 || field < 0 || !tokens.get(dot).symbol(".")
                    || tokens.get(field).kind() != GlslLexer.Kind.IDENTIFIER) {
                return "unknown";
            }
            String fieldName = tokens.get(field).text();
            String replacement = fogFieldValue(fieldName, required);
            if (replacement == null) {
                return fieldName;
            }
            tokens.set(index, new GlslLexer.Token(GlslLexer.Kind.TRIVIA, replacement));
            tokens.set(dot, new GlslLexer.Token(GlslLexer.Kind.TRIVIA, ""));
            tokens.set(field, new GlslLexer.Token(GlslLexer.Kind.TRIVIA, ""));
        }
        return null;
    }

    /**
     * The expression that serves one gl_Fog field, or null for one Chimera does not serve. Iris's iris_Fog
     * uniforms are separate from the pack's fogStart and fogDensity, and latched per program and frame.
     */
    private static String fogFieldValue(String fieldName, Map<String, String> required) {
        return switch (fieldName) {
            case "start" -> fogUniform(required, "iris_FogStart", "float");
            case "end" -> fogUniform(required, "iris_FogEnd", "float");
            case "density" -> fogUniform(required, "iris_FogDensity", "float");
            case "color" -> fogUniform(required, "iris_FogColor", "vec4");
            case "scale" -> "(1.0 / (" + fogUniform(required, "iris_FogEnd", "float") + " - "
                    + fogUniform(required, "iris_FogStart", "float") + "))";
            default -> null;
        };
    }

    private static String fogUniform(Map<String, String> required, String name, String type) {
        required.put(name, type);
        return name;
    }

    /**
     * Starts every vertex output the shader references at zero: GL drivers leave 0 in an output a path never
     * writes, where Vulkan leaves it undefined. A source the scanner cannot read, or without main, is unchanged.
     */
    private static String zeroReferencedOutputs(String source) {
        GlslInterfaceScanner.StageInterface stage = GlslInterfaceScanner.scan(source, true);
        if (!stage.deviations().isEmpty()) {
            return source;
        }
        List<String> statements = new ArrayList<>();
        for (GlslInterfaceScanner.Declaration output : stage.outputs()) {
            String statement = zeroStatement(output);
            if (statement != null && !source.contains(statement)) {
                statements.add(statement);
            }
        }
        if (statements.isEmpty()) {
            return source;
        }
        try {
            return GlslTokenRewriter.prependMainPrologue(source, String.join("\n", statements));
        } catch (IllegalArgumentException noMain) {
            return source;
        }
    }

    /** {@code name = T(0);} for a referenced output of a built-in type, or null to leave it alone. */
    private static String zeroStatement(GlslInterfaceScanner.Declaration output) {
        // an unread output is dropped as dead, so it gets no write that would keep it alive
        // iris_FogFragCoord has Iris's own zero, added with its declaration
        if (!output.referenced() || output.name().startsWith("gl_") || output.name().equals(FOG_FRAG_COORD)
                || !ZEROABLE_TYPE.matcher(output.type()).matches()) {
            return null;
        }
        String zero = CrossStageRepair.zero(output.type());
        if (output.arraySize() == 0) {
            return output.name() + " = " + zero + ";";
        }
        return "for (int chimeraZeroIndex = 0; chimeraZeroIndex < " + output.arraySize()
                + "; chimeraZeroIndex++) " + output.name() + "[chimeraZeroIndex] = " + zero + ";";
    }

    /** Renames gl_FogFragCoord to Iris's ordinary varying; true when the source uses it. */
    private static boolean renameFogFragCoord(List<GlslLexer.Token> tokens) {
        boolean found = false;
        for (int index = 0; index < tokens.size(); index++) {
            if (tokens.get(index).identifier("gl_FogFragCoord")) {
                tokens.set(index, new GlslLexer.Token(GlslLexer.Kind.IDENTIFIER, FOG_FRAG_COORD));
                found = true;
            }
        }
        return found;
    }

    /** The legacy normalisation of a geometry or tessellation stage, all of it one needs. */
    static String normalizeBetween(String source) {
        if (source == null) return null;
        List<GlslLexer.Token> tokens = new ArrayList<>(GlslLexer.lex(source));
        giveFloatsTheirPoint(tokens);
        return withExpressions(GlslLexer.render(tokens));
    }

    private static String withExpressions(String source) {
        return GlslTokenRewriter.replaceIdentifiers(source, EXPRESSIONS);
    }

    /**
     * Replaces a graphics stage's built-ins Vulkan lacks: its legacy varyings ({@link #renameLegacyVaryings}),
     * and outside the vertex stage the reads of an unwritten gl_FragDepth ({@link UnwrittenFragDepth}). Returns
     * the varyings the source now uses.
     */
    private static Set<String> renameStageBuiltins(GlslTree tree, List<GlslLexer.Token> tokens, boolean vertexStage,
                                                   Set<String> privateGlobals) {
        if (!vertexStage) UnwrittenFragDepth.readRasterDepth(tree, tokens);
        return renameLegacyVaryings(tokens, vertexStage, privateGlobals);
    }

    /**
     * Renames the legacy colour and texture-coordinate varyings to ordinary ones, and {@link #VERTEX_COLORS} to
     * globals in {@code privateGlobals}. A non-literal gl_TexCoord index is left for the compiler to reject.
     * Returns the varyings the source now uses.
     */
    private static Set<String> renameLegacyVaryings(List<GlslLexer.Token> tokens, boolean vertexStage,
                                                    Set<String> privateGlobals) {
        Set<String> varyings = new TreeSet<>();
        for (int index = 0; index < tokens.size(); index++) {
            GlslLexer.Token token = tokens.get(index);
            if (token.kind() != GlslLexer.Kind.IDENTIFIER) continue;
            String name = legacyVarying(tokens, index, vertexStage);
            if (vertexStage && VERTEX_COLORS.contains(token.text())) {
                String global = "chimera_" + token.text().substring(3);
                privateGlobals.add(global);
                tokens.set(index, new GlslLexer.Token(GlslLexer.Kind.IDENTIFIER, global));
                continue;
            }
            if (name == null) continue;
            varyings.add(name);
            tokens.set(index, new GlslLexer.Token(GlslLexer.Kind.IDENTIFIER, name));
        }
        return varyings;
    }

    /** The ordinary varying that stands for the legacy one at {@code index} in this stage, or null. */
    private static String legacyVarying(List<GlslLexer.Token> tokens, int index, boolean vertexStage) {
        return switch (tokens.get(index).text()) {
            case "gl_FrontSecondaryColor" -> vertexStage ? "chimera_SecondaryColor" : null;
            case "gl_Color" -> vertexStage ? null : FRAGMENT_COLOR;
            case "gl_SecondaryColor" -> vertexStage ? null : "chimera_SecondaryColor";
            case "gl_TexCoord" -> texCoordVarying(tokens, index);
            default -> null;
        };
    }

    /** {@code chimera_TexCoordN} for {@code gl_TexCoord[N]}, clearing the subscript; null for any other index. */
    private static String texCoordVarying(List<GlslLexer.Token> tokens, int name) {
        int open = GlslLexer.nextSignificant(tokens, name);
        int number = open < 0 ? -1 : GlslLexer.nextSignificant(tokens, open);
        int close = number < 0 ? -1 : GlslLexer.nextSignificant(tokens, number);
        if (close < 0 || !tokens.get(open).symbol("[") || !tokens.get(close).symbol("]")
                || !tokens.get(number).text().matches("\\d+")) {
            return null;
        }
        String varying = "chimera_TexCoord" + Integer.parseInt(tokens.get(number).text());
        for (int index = name + 1; index <= close; index++) {
            tokens.set(index, new GlslLexer.Token(GlslLexer.Kind.TRIVIA, ""));
        }
        return varying;
    }

    private static Result unsupported(String field) {
        return new Result(null, List.of("LEGACY_FOG_FIELD_UNSUPPORTED:" + field), false);
    }

    /** The declared type of a uniform, or null when the source does not declare it. */
    private static String declaredUniformType(GlslTree tree, String name) {
        for (GlslDeclarations.Variable variable : GlslDeclarations.variables(tree)) {
            if (variable.qualified("uniform") && variable.name().equals(name)) return variable.type();
        }
        return null;
    }

    /** {@code source} with {@code declarations} on the lines after its #version line, or first. */
    private static String insertDeclarations(String source, String declarations) {
        GlslTree tree = GlslTree.parse(source);
        GlslTree.Directive version = versionDirective(tree);
        int end = version == null ? -1
                : GlslDeclarations.tailEnd(source, tree.offset(version.range().end()), REST_OF_LINE);
        if (end >= 0) {
            return source.substring(0, end) + declarations + source.substring(end);
        }
        return declarations + source;
    }
}
