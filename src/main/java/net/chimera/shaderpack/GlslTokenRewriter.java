// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Rewrites for the legacy-to-Vulkan GLSL bridge. Function and declaration rewrites edit the parse tree; the
 * rest work on tokens, since the tree holds expressions as token ranges.
 */
public final class GlslTokenRewriter {
    private GlslTokenRewriter() {}

    /**
     * Blanks unreachable function definitions, keeping their line breaks so line numbers hold, and their
     * directive lines, since a {@code #define} there holds for the rest of the file.
     */
    static String removeUnreachableFunctions(
            String source, GlslResourceUsage.Analysis usage
    ) {
        if (source == null || usage == null || !usage.successful()
                || usage.unreachableFunctions().isEmpty()) {
            return source;
        }
        GlslTree tree = GlslTree.parse(source);
        boolean[] directives = tree.directiveTokens();
        List<GlslTree.Edit> edits = new ArrayList<>();
        for (GlslResourceUsage.FunctionDefinition function : usage.unreachableFunctions()) {
            int run = -1;
            for (int index = function.definitionStart(); index <= function.definitionEnd() + 1; index++) {
                boolean blank = index <= function.definitionEnd() && !directives[index];
                if (blank && run < 0) run = index;
                if (blank || run < 0) continue;
                edits.add(new GlslTree.Edit(new GlslTree.Range(run, index),
                        lineBreaks(tree.text(new GlslTree.Range(run, index)))));
                run = -1;
            }
        }
        return tree.print(edits);
    }

    private static String lineBreaks(String text) {
        StringBuilder result = new StringBuilder();
        for (int index = 0; index < text.length(); index++) {
            char value = text.charAt(index);
            if (value == '\r' || value == '\n') {
                result.append(value);
            }
        }
        return result.toString();
    }

    static String replaceIdentifiers(String source, Map<String, String> replacements) {
        List<GlslLexer.Token> tokens = new ArrayList<>(GlslLexer.lex(source));
        for (int index = 0; index < tokens.size(); index++) {
            GlslLexer.Token token = tokens.get(index);
            if (token.kind() != GlslLexer.Kind.IDENTIFIER) {
                continue;
            }
            String replacement = replacements.get(token.text());
            if (replacement != null) {
                tokens.set(index, new GlslLexer.Token(GlslLexer.Kind.IDENTIFIER, replacement));
            }
        }
        return GlslLexer.render(tokens);
    }

    /** Renames a sampler but not a call spelled the same, such as OptiFine's atlas named {@code texture}. */
    static String renameSamplerIdentifier(String source, String sampler, String replacement) {
        if (source == null || sampler == null || replacement == null || sampler.equals(replacement)) {
            return source;
        }
        List<GlslLexer.Token> tokens = new ArrayList<>(GlslLexer.lex(source));
        for (int index = 0; index < tokens.size(); index++) {
            GlslLexer.Token token = tokens.get(index);
            if (!token.identifier(sampler)) {
                continue;
            }
            int next = GlslLexer.nextSignificant(tokens, index);
            if (next >= 0 && tokens.get(next).symbol("(")) {
                continue;
            }
            tokens.set(index, new GlslLexer.Token(GlslLexer.Kind.IDENTIFIER, replacement));
        }
        return GlslLexer.render(tokens);
    }

    private static final Map<String, String> TEXTURE_CALLS = Map.ofEntries(
            Map.entry("texture2D", "texture"), Map.entry("texture3D", "texture"),
            Map.entry("texture2DLod", "textureLod"), Map.entry("texture3DLod", "textureLod"),
            Map.entry("texture2DProj", "textureProj"), Map.entry("texture3DProj", "textureProj"),
            Map.entry("texture2DGrad", "textureGrad"), Map.entry("texture2DGradARB", "textureGrad"),
            Map.entry("texture3DGrad", "textureGrad"), Map.entry("textureSize2D", "textureSize"),
            Map.entry("texelFetch2D", "texelFetch"), Map.entry("texelFetch3D", "texelFetch"));

    public static String rewriteTextureCalls(String source) {
        GlslTree tree = GlslTree.parse(source);
        List<GlslLexer.Token> tokens = new ArrayList<>(tree.tokens());
        // a program's own function of one of these names would call itself once renamed
        Set<String> userDefined = userDefinedFunctions(tree, TEXTURE_CALLS.keySet());
        for (int index = 0; index < tokens.size(); index++) {
            GlslLexer.Token token = tokens.get(index);
            String replacement = TEXTURE_CALLS.get(token.text());
            if (token.kind() != GlslLexer.Kind.IDENTIFIER || replacement == null
                    || userDefined.contains(token.text())) {
                continue;
            }
            int open = GlslLexer.nextSignificant(tokens, index);
            if (open < 0 || !tokens.get(open).symbol("(")) {
                continue;
            }
            if (GlslLexer.matching(tokens, open, "(", ")") < 0) {
                throw new IllegalArgumentException("unbalanced texture call");
            }
            tokens.set(index, new GlslLexer.Token(GlslLexer.Kind.IDENTIFIER, replacement));
        }
        return GlslLexer.render(tokens);
    }

    /** Vulkan GLSL reserves {@code sampler}; legacy GL allows it as a function parameter name. */
    static String renameReservedSamplerParameters(String source) {
        if (source == null || !source.contains("sampler")) return source;
        if (!GlslResourceUsage.analyze(source).successful()) return source;
        GlslTree tree = GlslTree.parse(source);
        String replacement = uniqueIdentifier(source, "chimeraSamplerParameter");
        List<GlslTree.Edit> edits = new ArrayList<>();
        for (GlslTree.External external : tree.externals()) {
            if (!(external instanceof GlslTree.Function function) || function.body() == null
                    || function.parameters().stream().noneMatch(value -> tree.text(value.name()).equals("sampler"))) {
                continue;
            }
            for (int index = function.range().start(); index < function.range().end(); index++) {
                if (tree.tokens().get(index).identifier("sampler")) {
                    edits.add(new GlslTree.Edit(new GlslTree.Range(index, index + 1), replacement));
                }
            }
        }
        return edits.isEmpty() ? source : tree.print(edits);
    }

    /**
     * Converts legacy shadow lookups to inline expressions on the sampler's type: a sampler parameter's own
     * inside its function, else the uniform's in {@code samplerTypes}.
     */
    static String rewriteShadowCalls(String source, Map<String, String> samplerTypes) {
        List<GlslLexer.Token> tokens = new ArrayList<>(GlslLexer.lex(source));
        GlslTree tree = GlslTree.parse(source);
        // a program's own function of one of these names keeps its calls, as Iris leaves them
        Set<String> userDefined = userDefinedFunctions(tree, LEGACY_SHADOW_CALLS);
        // innermost calls first, so a nested lookup is already rewritten when the outer one renders its coordinate
        for (int index = tokens.size() - 1; index >= 0; index--) {
            GlslLexer.Token token = tokens.get(index);
            if (token.kind() != GlslLexer.Kind.IDENTIFIER || !LEGACY_SHADOW_CALLS.contains(token.text())
                    || userDefined.contains(token.text())) {
                continue;
            }
            int open = GlslLexer.nextSignificant(tokens, index);
            int close = open < 0 ? -1 : GlslLexer.matching(tokens, open, "(", ")");
            if (open < 0 || !tokens.get(open).symbol("(") || close < 0) {
                throw new IllegalArgumentException("unbalanced legacy shadow call");
            }
            tokens.set(index, raw(legacyShadowExpression(tokens, index, close, samplerTypes, tree)));
            for (int clear = index + 1; clear <= close; clear++) {
                tokens.set(clear, raw(""));
            }
        }
        return ShadowReferences.clamp(GlslLexer.render(tokens), samplerTypes);
    }

    private static final Set<String> LEGACY_SHADOW_CALLS = Set.of("shadow2D", "shadow2DLod", "texture2DShadow");

    /** The inline expression for the legacy shadow call at {@code call}, whose arguments close at {@code close}. */
    private static String legacyShadowExpression(List<GlslLexer.Token> tokens, int call, int close,
                                                 Map<String, String> samplerTypes, GlslTree tree) {
        String function = tokens.get(call).text();
        int open = GlslLexer.nextSignificant(tokens, call);
        List<int[]> arguments = argumentRanges(tokens, open + 1, close);
        boolean lodCall = function.equals("shadow2DLod");
        int expectedArguments = lodCall ? 3 : 2;
        if (arguments.size() != expectedArguments) {
            throw new IllegalArgumentException("invalid legacy shadow argument count");
        }
        int samplerToken = singleIdentifier(tokens, arguments.get(0));
        String sampler = tokens.get(samplerToken).text();
        String samplerType = parameterType(tree, samplerToken);
        if (samplerType == null && samplerTypes != null) samplerType = samplerTypes.get(sampler);
        if (samplerType == null) {
            throw new IllegalArgumentException("legacy shadow sampler is not declared: " + sampler);
        }
        String coordinate = argumentText(tokens, arguments.get(1));
        String lod = lodCall ? argumentText(tokens, arguments.get(2)) : null;
        String test = shadowTest(samplerType, sampler, coordinate, lod);
        return function.equals("texture2DShadow") ? test : "vec4(" + test + ")";
    }

    /**
     * The scalar shadow test: a compare sampler's own lookup, or a step against a depth
     * texture's red channel. {@code lod} is null for a lookup without one.
     */
    private static String shadowTest(String samplerType, String sampler, String coordinate, String lod) {
        String lookup = lod == null ? "texture(" : "textureLod(";
        String lodArgument = lod == null ? "" : ", " + lod;
        if (samplerType.equals("sampler2DShadow")) {
            return lookup + sampler + ", " + coordinate + lodArgument + ")";
        }
        if (samplerType.equals("sampler2D")) {
            return "step(" + coordinate + ".z, " + lookup + sampler + ", " + coordinate + ".xy" + lodArgument
                    + ").r)";
        }
        throw new IllegalArgumentException("unsupported legacy shadow sampler type: " + samplerType);
    }

    /**
     * Appends statements at the end of main's body, as glsl-transformer's appendMainFunctionBody does for
     * Iris, so a {@code return} earlier in main skips them.
     */
    static String appendMainBody(String source, String statements) {
        if (source == null || statements == null || statements.isBlank()) return source;
        GlslTree tree = GlslTree.parse(source);
        int close = mainDefinition(tree).body().range().end() - 1;
        return tree.print(List.of(new GlslTree.Edit(new GlslTree.Range(close, close), indent(statements) + "\n")));
    }

    private static final Set<String> INTERFACE_QUALIFIERS = Set.of("uniform", "attribute", "varying", "in", "out");

    /**
     * Splits {@code [layout(...)] [writeonly] uniform T a, b[2], c = x;} into one declaration per name, so every
     * per-name rewriter finds each one, and a stage's inputs and outputs likewise. Each has a line of its own, with
     * no block comment before, in or after it, and its array size after the name. A target directive inside one,
     * where Iris still finds it, moves to the line before. Interface blocks and struct-typed lists are left alone.
     */
    static String splitInterfaceDeclarators(String source) {
        if (source == null) return null;
        GlslTree tree = GlslTree.parse(source);
        List<GlslTree.Edit> edits = new ArrayList<>();
        int previousEnd = 0;
        for (GlslTree.External external : tree.externals()) {
            int previous = previousEnd;
            previousEnd = external.range().end();
            if (!(external instanceof GlslTree.Declaration declaration) || !interfaceVariables(tree, declaration)) {
                continue;
            }
            int start = declaration.range().start();
            int end = declaration.range().end();
            if (!startsLine(tree.text(new GlslTree.Range(previous, start)), previous == 0)) {
                edits.add(new GlslTree.Edit(new GlslTree.Range(start, start), "\n"));
            }
            if (declaration.declarators().size() > 1 || !declaration.type().arrays().isEmpty()
                    || !withoutComments(tree, declaration.range()).equals(tree.text(declaration.range()))) {
                edits.add(new GlslTree.Edit(declaration.range(),
                        targetDirectives(tree, declaration.range()) + onePerName(tree, declaration)));
            }
            if (blockCommentFollows(tree, end)) edits.add(new GlslTree.Edit(new GlslTree.Range(end, end), "\n"));
        }
        return edits.isEmpty() ? source : tree.print(edits);
    }

    private static boolean interfaceVariables(GlslTree tree, GlslTree.Declaration declaration) {
        return declaration.type() != null && declaration.type().struct() == null && declaration.qualifiers().stream()
                .anyMatch(value -> INTERFACE_QUALIFIERS.contains(tree.text(value.keyword())));
    }

    /** Whether only spaces stand before a declaration on its line, given the text since the one before it. */
    private static boolean startsLine(String before, boolean first) {
        int line = before.lastIndexOf('\n');
        return (line >= 0 || first) && before.substring(line + 1).isBlank();
    }

    /** One declaration per line for each name, each with the qualifiers and type as written. */
    private static String onePerName(GlslTree tree, GlslTree.Declaration declaration) {
        GlslTree.Range type = declaration.type().range();
        List<GlslTree.Range> sizes = declaration.type().arrays();
        int typeEnd = sizes.isEmpty() ? type.end() : sizes.get(0).start();
        String prefix = withoutComments(tree, new GlslTree.Range(declaration.range().start(), typeEnd));
        String size = withoutComments(tree, new GlslTree.Range(typeEnd, type.end()));
        return declaration.declarators().stream().map(declarator -> {
            int named = declarator.arrays().isEmpty() ? declarator.name() + 1
                    : declarator.arrays().get(declarator.arrays().size() - 1).end();
            return prefix + " " + withoutComments(tree, new GlslTree.Range(declarator.range().start(), named)) + size
                    + withoutComments(tree, new GlslTree.Range(named, declarator.range().end())) + ";";
        }).collect(Collectors.joining("\n"));
    }

    private static String targetDirectives(GlslTree tree, GlslTree.Range range) {
        return tree.tokens().subList(range.start(), range.end()).stream().filter(GlslTokenRewriter::comment)
                .map(GlslLexer.Token::text).filter(PostTargetPlan.TARGET_COMMENT.asPredicate())
                .map(directive -> directive + "\n").collect(Collectors.joining());
    }

    private static String withoutComments(GlslTree tree, GlslTree.Range range) {
        return tree.tokens().subList(range.start(), range.end()).stream()
                .map(token -> comment(token) ? " " : token.text()).collect(Collectors.joining());
    }

    private static boolean comment(GlslLexer.Token token) {
        return !token.significant() && (token.text().startsWith("/*") || token.text().startsWith("//"));
    }

    private static boolean blockCommentFollows(GlslTree tree, int index) {
        for (int current = index; current < tree.tokens().size(); current++) {
            GlslLexer.Token token = tree.tokens().get(current);
            if (token.significant() || token.text().contains("\n") && !token.text().startsWith("/*")) return false;
            if (comment(token)) return token.text().startsWith("/*");
        }
        return false;
    }

    /** Any built-in but the limits and a compute's group size, which are constants. */
    private static final Pattern BUILT_IN_VARIABLE = Pattern.compile("gl_(?!M(?:ax|in)[A-Z]|WorkGroupSize$)\\w+");

    /**
     * Drops {@code const} from globals whose initializer reads a variable, a built-in one included, or calls a
     * function of the source, which desktop GL drivers accept and Vulkan GLSL refuses. Every other global keeps it,
     * for the array sizes that need it and the settings read from lines such as
     * {@code const int colortex0Format = RGBA16F;}.
     */
    static String relaxNonConstantGlobals(String source) {
        if (source == null || !source.contains("const")) return source;
        GlslTree tree = GlslTree.parse(source);
        Set<String> variables = userDefinedFunctions(tree, null);
        List<GlslTree.Declaration> constants = new ArrayList<>();
        for (GlslTree.External external : tree.externals()) {
            if (external instanceof GlslTree.InterfaceBlock block) {
                block.instances().forEach(instance -> variables.add(tree.text(instance.name())));
                block.members().forEach(member -> variables.addAll(names(tree, member)));
            } else if (external instanceof GlslTree.Declaration declaration) {
                if (constantKeyword(tree, declaration) != null) constants.add(declaration);
                else variables.addAll(names(tree, declaration));
            }
        }
        List<GlslTree.Edit> edits = new ArrayList<>();
        // GLSL reads top down, so a constant is judged before the ones built from it
        for (GlslTree.Declaration declaration : constants) {
            if (declaration.declarators().stream().noneMatch(value -> readsAny(tree, value.initializer(), variables))) {
                continue;
            }
            variables.addAll(names(tree, declaration));
            edits.add(new GlslTree.Edit(constantKeyword(tree, declaration).range(), ""));
        }
        return edits.isEmpty() ? source : tree.print(edits);
    }

    private static List<String> names(GlslTree tree, GlslTree.Declaration declaration) {
        return declaration.declarators().stream().map(declarator -> tree.text(declarator.name())).toList();
    }

    private static GlslTree.Qualifier constantKeyword(GlslTree tree, GlslTree.Declaration declaration) {
        return declaration.qualifiers().stream()
                .filter(value -> tree.text(value.keyword()).equals("const")).findFirst().orElse(null);
    }

    /** Whether {@code range} names one of {@code variables} or a built-in variable, field accesses aside. */
    private static boolean readsAny(GlslTree tree, GlslTree.Range range, Set<String> variables) {
        if (range == null) return false;
        for (int index = range.start(); index < range.end(); index++) {
            String name = tree.text(index);
            if (tree.tokens().get(index).kind() != GlslLexer.Kind.IDENTIFIER
                    || !variables.contains(name) && !BUILT_IN_VARIABLE.matcher(name).matches()) {
                continue;
            }
            int before = GlslLexer.previousSignificant(tree.tokens(), index);
            if (before < 0 || !tree.tokens().get(before).symbol(".")) return true;
        }
        return false;
    }

    /** Inserts statements at the start of main's body, as Iris does with prependMainFunctionBody. */
    static String prependMainPrologue(String source, String prologue) {
        if (source == null || prologue == null || prologue.isBlank()) return source;
        GlslTree tree = GlslTree.parse(source);
        int open = mainDefinition(tree).body().range().start();
        return tree.print(List.of(new GlslTree.Edit(new GlslTree.Range(open + 1, open + 1),
                "\n" + indent(prologue))));
    }

    /** The source's one main definition; only {@code void main()} is supported. */
    static GlslTree.Function mainDefinition(GlslTree tree) {
        List<GlslTree.Function> mains = new ArrayList<>();
        for (GlslTree.External external : tree.externals()) {
            if (external instanceof GlslTree.Function function && function.body() != null
                    && tree.text(function.name()).equals("main")) {
                mains.add(function);
            }
        }
        if (mains.size() != 1) {
            throw new IllegalArgumentException(mains.isEmpty()
                    ? "main function is missing" : "main function is ambiguous");
        }
        GlslTree.Function main = mains.get(0);
        int returnType = GlslLexer.previousSignificant(tree.tokens(), main.name());
        if (returnType < 0 || !tree.tokens().get(returnType).identifier("void")) {
            throw new IllegalArgumentException("main signature is unsupported");
        }
        GlslTree.Range parameters = main.parameterList();
        if (GlslLexer.nextSignificant(tree.tokens(), parameters.start()) != parameters.end() - 1) {
            throw new IllegalArgumentException("main parameters are unsupported");
        }
        return main;
    }

    /** {@code base} with underscores appended until no identifier in the source spells it. */
    static String uniqueIdentifier(String source, String base) {
        String candidate = base == null || base.isBlank() ? "chimeraGenerated" : base;
        Set<String> identifiers = new HashSet<>();
        for (GlslLexer.Token token : GlslLexer.lex(source == null ? "" : source)) {
            if (token.kind() == GlslLexer.Kind.IDENTIFIER) identifiers.add(token.text());
        }
        while (identifiers.contains(candidate)) candidate += "_";
        return candidate;
    }

    private static String indent(String source) {
        String[] lines = source.split("\\R", -1);
        StringBuilder result = new StringBuilder();
        for (int index = 0; index < lines.length; index++) {
            if (index > 0) result.append('\n');
            result.append("    ").append(lines[index]);
        }
        return result.toString();
    }

    static List<int[]> argumentRanges(List<GlslLexer.Token> tokens, int start, int end) {
        List<int[]> ranges = new ArrayList<>();
        int argumentStart = start;
        int parentheses = 0;
        int brackets = 0;
        int braces = 0;
        for (int index = start; index < end; index++) {
            GlslLexer.Token token = tokens.get(index);
            if (token.symbol("(")) {
                parentheses++;
            } else if (token.symbol(")")) {
                parentheses--;
            } else if (token.symbol("[")) {
                brackets++;
            } else if (token.symbol("]")) {
                brackets--;
            } else if (token.symbol("{")) {
                braces++;
            } else if (token.symbol("}")) {
                braces--;
            } else if (token.symbol(",") && parentheses == 0 && brackets == 0 && braces == 0) {
                ranges.add(new int[] {argumentStart, index});
                argumentStart = index + 1;
            }
        }
        ranges.add(new int[] {argumentStart, end});
        return ranges;
    }

    /**
     * The names the source defines or declares as functions at file scope, among {@code candidates}
     * when they are given.
     */
    static Set<String> userDefinedFunctions(GlslTree tree, Set<String> candidates) {
        Set<String> defined = new HashSet<>();
        for (GlslTree.External external : tree.externals()) {
            if (external instanceof GlslTree.Function function
                    && (candidates == null || candidates.contains(tree.text(function.name())))) {
                defined.add(tree.text(function.name()));
            }
        }
        return defined;
    }

    /** The type of the function parameter the identifier at {@code token} names, or null for any other name. */
    static String parameterType(GlslTree tree, int token) {
        GlslTree.Binding binding = tree.resolve(token);
        return binding != null && binding.node() instanceof GlslTree.Parameter parameter
                ? tree.text(parameter.type().range()) : null;
    }

    /** The token index of the one identifier in {@code range}. */
    private static int singleIdentifier(List<GlslLexer.Token> tokens, int[] range) {
        int first = -1;
        int last = -1;
        for (int index = range[0]; index < range[1]; index++) {
            if (!tokens.get(index).significant()) {
                continue;
            }
            if (first < 0) {
                first = index;
            }
            last = index;
        }
        if (first < 0 || first != last || tokens.get(first).kind() != GlslLexer.Kind.IDENTIFIER) {
            throw new IllegalArgumentException("legacy shadow sampler must be an identifier");
        }
        return first;
    }

    private static String argumentText(List<GlslLexer.Token> tokens, int[] range) {
        return GlslLexer.render(tokens.subList(range[0], range[1])).trim();
    }

    /** The private global a discarded gl_FragData[N] write goes to (PostTargetPlan.discardedOutputs). */
    static final String DISCARDED_OUTPUT = "chimeraDiscardedFragData";

    static String rewritePostOutputs(String source, PostTargetPlan targetPlan) {
        List<GlslLexer.Token> tokens = new ArrayList<>(GlslLexer.lex(source));
        for (int index = 0; index < tokens.size(); index++) {
            GlslLexer.Token token = tokens.get(index);
            if (token.identifier("gl_FragColor")) {
                // output 0, discarded like gl_FragData[0] when an empty route gives it no buffer
                tokens.set(index, identifier(targetPlan == null ? "chimeraFragColor0" : postOutputName(targetPlan, 0)));
                continue;
            }
            if (!token.identifier("gl_FragData")) {
                continue;
            }
            int open = GlslLexer.nextSignificant(tokens, index);
            int number = open < 0 ? -1 : GlslLexer.nextSignificant(tokens, open);
            int close = number < 0 ? -1 : GlslLexer.nextSignificant(tokens, number);
            if (open < 0 || number < 0 || close < 0
                    || !tokens.get(open).symbol("[")
                    || tokens.get(number).kind() != GlslLexer.Kind.NUMBER
                    || !tokens.get(close).symbol("]")) {
                throw new IllegalArgumentException("invalid gl_FragData access");
            }
            tokens.set(index, identifier(postOutputName(targetPlan, fragDataLocation(tokens.get(number)))));
            tokens.set(open, raw(""));
            tokens.set(number, raw(""));
            tokens.set(close, raw(""));
        }
        return GlslLexer.render(tokens);
    }

    private static int fragDataLocation(GlslLexer.Token number) {
        try {
            return Integer.parseInt(number.text());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("non-constant gl_FragData index");
        }
    }

    /** The output a {@code gl_FragData[location]} write goes to under the target plan. */
    private static String postOutputName(PostTargetPlan targetPlan, int location) {
        boolean discarded = targetPlan != null && targetPlan.discardedOutputs().contains(location);
        if (!discarded && (targetPlan == null || !targetPlan.outputLocations().contains(location))) {
            throw new IllegalArgumentException("fragment output is not in the target plan");
        }
        return (discarded ? DISCARDED_OUTPUT : "chimeraFragColor") + location;
    }

    /** Writes to {@code gl_FragColor} or {@code gl_FragData[0]} go to {@code output}. */
    static String rewriteSingleOutput(String source, String output) {
        List<GlslLexer.Token> tokens = new ArrayList<>(GlslLexer.lex(source));
        for (int index = 0; index < tokens.size(); index++) {
            GlslLexer.Token token = tokens.get(index);
            if (token.identifier("gl_FragColor")) {
                tokens.set(index, identifier(output));
                continue;
            }
            if (!token.identifier("gl_FragData")) {
                continue;
            }
            int open = GlslLexer.nextSignificant(tokens, index);
            int number = open < 0 ? -1 : GlslLexer.nextSignificant(tokens, open);
            int close = number < 0 ? -1 : GlslLexer.nextSignificant(tokens, number);
            if (open < 0 || number < 0 || close < 0
                    || !tokens.get(open).symbol("[")
                    || !tokens.get(number).kind().equals(GlslLexer.Kind.NUMBER)
                    || !tokens.get(close).symbol("]")) {
                continue;
            }
            if (!tokens.get(number).text().equals("0")) {
                continue;
            }
            tokens.set(index, identifier(output));
            tokens.set(open, raw(""));
            tokens.set(number, raw(""));
            tokens.set(close, raw(""));
        }
        return GlslLexer.render(tokens);
    }

    /** True when {@code name} appears as an identifier token, outside comments and literals. */
    public static boolean containsIdentifier(String source, String name) {
        if (source == null || !source.contains(name)) return false;
        for (GlslLexer.Token token : GlslLexer.lex(source)) {
            if (token.identifier(name)) {
                return true;
            }
        }
        return false;
    }

    /** True when an identifier token, outside comments and literals, is one {@code accepted} takes. */
    public static boolean containsIdentifier(String source, Predicate<String> accepted) {
        return firstIdentifier(source, accepted) != null;
    }

    /** The first identifier token, outside comments and literals, that {@code accepted} takes, or null. */
    public static String firstIdentifier(String source, Predicate<String> accepted) {
        if (source == null) return null;
        for (GlslLexer.Token token : GlslLexer.lex(source)) {
            if (token.kind() == GlslLexer.Kind.IDENTIFIER && accepted.test(token.text())) return token.text();
        }
        return null;
    }

    public static int identifierCount(String source, String name) {
        if (source == null || !source.contains(name)) return 0;
        int count = 0;
        for (GlslLexer.Token token : GlslLexer.lex(source)) {
            if (token.identifier(name)) count++;
        }
        return count;
    }

    private static GlslLexer.Token identifier(String value) {
        return new GlslLexer.Token(GlslLexer.Kind.IDENTIFIER, value);
    }

    private static GlslLexer.Token raw(String value) {
        return new GlslLexer.Token(GlslLexer.Kind.TRIVIA, value);
    }
}
