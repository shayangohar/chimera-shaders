// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Serves an Iris uniform whose value a program fixes, or reads under another name, by rewriting the program's
 * source: every reference that resolves to the file-scope declaration reads the given expression. Iris disables a
 * declaration of another type ("Wrong uniform type"), so it reads its initialiser or zero, though an int uniform
 * declared bool is still set.
 */
public final class ServedUniforms {
    private ServedUniforms() {}

    static String serve(String source, String name, String type, String value) {
        if (source == null || !GlslTokenRewriter.containsIdentifier(source, name)) return source;
        GlslTree tree = GlslDeclarations.parseOrNull(source);
        GlslDeclarations.Variable uniform = tree == null ? null : GlslDeclarations.variables(tree).stream()
                .filter(variable -> variable.name().equals(name) && variable.qualified("uniform"))
                .findFirst().orElse(null);
        if (uniform == null) return source;
        String served = servedValue(tree, uniform, type, value);
        List<GlslTree.Edit> edits = new ArrayList<>();
        edits.add(new GlslTree.Edit(uniform.declaration().range(), withoutDeclarator(tree, uniform)));
        List<GlslLexer.Token> tokens = tree.tokens();
        for (int index = 0; index < tokens.size(); index++) {
            if (uniform.declaration().range().contains(index) || !tokens.get(index).identifier(name)) continue;
            GlslTree.Binding binding = tree.resolve(index);
            if (binding != null && binding.node() == uniform.declarator()) {
                edits.add(new GlslTree.Edit(new GlslTree.Range(index, index + 1), served));
            }
        }
        return tree.print(edits);
    }

    /**
     * {@code source} with each of {@code names} read as GL leaves an unset uniform: its initialiser, or zero. Each
     * name served is added to {@code served}.
     */
    static String serveUnset(String source, Collection<String> names, List<String> served) {
        String result = source;
        for (String name : names) {
            String next = serve(result, name, "", "");
            if (!next.equals(result)) served.add(name);
            result = next;
        }
        return result;
    }

    /** The value a declaration reads: Iris's in its type, or a disabled uniform's initialiser or zero. */
    private static String servedValue(GlslTree tree, GlslDeclarations.Variable uniform, String type, String value) {
        String declared = uniform.type();
        if (declared.equals(type)) return value;
        if (declared.equals("bool") && type.equals("int")) return "bool(" + value + ")";
        GlslTree.Range initializer = uniform.declarator().initializer();
        return initializer != null ? "(" + tree.text(initializer) + ")" : declared + "(0)";
    }

    /** The uniforms a fullscreen pass reads as constants ({@link #servePostValues}). */
    static final List<String> POST_VALUES = List.of("fogMode", "fogShape", "blendFunc");

    /**
     * Serves the values Iris fixes for a fullscreen pass: FogMode.OFF's and blendFunc. blendFunc reads zero unless
     * an enabled {@code blend.<pass>} directive sets it, which only CompositeRenderer applies.
     */
    static String servePostValues(String source, PackBlendPlan.Mode passBlend) {
        int[] blend = passBlend == null ? new int[4] : passBlend.glFunc();
        String blendFunc = "ivec4(" + blend[0] + ", " + blend[1] + ", " + blend[2] + ", " + blend[3] + ")";
        return serve(serveFogOff(source), "blendFunc", "ivec4", blendFunc);
    }

    /** FogMode.OFF's fogMode 0 and fogShape -1; Iris builds every fullscreen pass and compute without fog. */
    static String serveFogOff(String source) {
        return serve(serve(source, "fogMode", "int", "0"), "fogShape", "int", "-1");
    }

    /**
     * A compute stage's source as Iris compiles it: unset uniforms read their initialisers and set ones lose them.
     * Fog reads FogMode.OFF's values.
     */
    public static Compute computeSource(String source, Predicate<String> irisSets) {
        String initialized = readInitializers(source, irisSets).source();
        String served = serveFogOff(withoutSetInitializers(initialized, irisSets));
        LegacyShaderNormalizer.Result normalized = LegacyShaderNormalizer.normalizeCompute(served);
        if (normalized.successful()) return new Compute(normalized.source(), List.of());
        return new Compute(served, normalized.deviations().isEmpty()
                ? List.of("SOURCE_NORMALIZATION_FAILED") : normalized.deviations());
    }

    /** When the normaliser fails, {@code deviations} says why and {@code source} is fit only for analysis. */
    public record Compute(String source, List<String> deviations) {}

    /**
     * Drops the initialiser of each file-scope uniform Iris sets: Iris's upload replaces it before any read, and
     * Vulkan GLSL takes no initialiser on a uniform.
     */
    static String withoutSetInitializers(String source, Predicate<String> irisSets) {
        if (source == null || !source.contains("=")) return source;
        GlslTree tree = GlslDeclarations.parseOrNull(source);
        if (tree == null) return source;
        List<GlslTree.Edit> edits = new ArrayList<>();
        for (GlslDeclarations.Variable variable : GlslDeclarations.variables(tree)) {
            GlslTree.Declarator declarator = variable.declarator();
            if (!variable.qualified("uniform") || declarator.initializer() == null
                    || !irisSets.test(variable.name())) {
                continue;
            }
            int end = declarator.arrays().isEmpty() ? declarator.name() + 1
                    : declarator.arrays().get(declarator.arrays().size() - 1).end();
            edits.add(new GlslTree.Edit(new GlslTree.Range(end, declarator.initializer().end()), ""));
        }
        return edits.isEmpty() ? source : tree.print(edits);
    }

    /** A source whose initialised unset uniforms became constants, and their names. */
    record Initialized(String source, List<String> names) {}

    /** Types the uniform block does not carry. */
    private static final Pattern UNCARRIED_TYPE = Pattern.compile("uint|[ub]vec[234]|mat[23]|mat[234]x[234]");

    /**
     * Rewrites each file-scope uniform Iris never sets as the one constant GL reads: its initialiser, which no
     * glUniform call replaces, or zero where the uniform block does not carry its type, and then nothing at all if
     * it is never read. Any other reads zero through UniformRegistry.unsetDescriptor.
     */
    static Initialized readInitializers(String source, Predicate<String> irisSets) {
        if (source == null || !source.contains("uniform")) return new Initialized(source, List.of());
        GlslTree tree = GlslDeclarations.parseOrNull(source);
        if (tree == null) return new Initialized(source, List.of());
        // a constant may be declared only once, so one stands for all of a name
        Map<String, List<GlslDeclarations.Variable>> unset = new LinkedHashMap<>();
        for (GlslDeclarations.Variable variable : GlslDeclarations.variables(tree)) {
            if (variable.qualified("uniform") && !irisSets.test(variable.name())) {
                unset.computeIfAbsent(variable.name(), key -> new ArrayList<>()).add(variable);
            }
        }
        List<String> names = new ArrayList<>();
        Map<GlslTree.Declaration, List<GlslDeclarations.Variable>> replaced = new LinkedHashMap<>();
        Map<GlslTree.Declaration, List<String>> constants = new HashMap<>();
        unset.forEach((name, declared) -> {
            String constant = unsetValue(source, tree, declared);
            if (constant == null) return;
            declared.forEach(variable -> replaced.computeIfAbsent(variable.declaration(), key -> new ArrayList<>())
                    .add(variable));
            if (constant.isEmpty()) return;
            names.add(name);
            constants.computeIfAbsent(declared.getFirst().declaration(), key -> new ArrayList<>()).add(constant);
        });
        if (replaced.isEmpty()) return new Initialized(source, List.of());
        List<GlslTree.Edit> edits = new ArrayList<>();
        replaced.forEach((declaration, variables) -> {
            List<String> lines = new ArrayList<>(constants.getOrDefault(declaration, List.of()));
            String rest = without(tree, declaration, variables);
            if (!rest.isEmpty()) lines.add(rest);
            edits.add(new GlslTree.Edit(declaration.range(), String.join("\n", lines)));
        });
        return new Initialized(tree.print(edits), List.copyOf(names));
    }

    /**
     * The constant for an unset uniform with all its declarations; empty when nothing reads it, and null for one that
     * stays a uniform.
     */
    private static String unsetValue(String source, GlslTree tree, List<GlslDeclarations.Variable> declared) {
        for (GlslDeclarations.Variable variable : declared) {
            if (variable.declarator().initializer() != null) {
                return "const " + tree.text(variable.declaration().type().range()) + " "
                        + tree.text(variable.declarator().range()) + ";";
            }
        }
        GlslDeclarations.Variable first = declared.getFirst();
        if (!UNCARRIED_TYPE.matcher(first.type()).matches()) return null;
        if (GlslTokenRewriter.identifierCount(source, first.name()) == declared.size()) return "";
        return first.declarator().arrays().isEmpty()
                ? "const " + first.type() + " " + first.name() + " = " + first.type() + "(0);" : null;
    }

    /** The declaration without the served declarator; empty when it declares only that. */
    private static String withoutDeclarator(GlslTree tree, GlslDeclarations.Variable uniform) {
        return without(tree, uniform.declaration(), List.of(uniform));
    }

    /** The declaration without the given declarators; empty when it declares only those. */
    private static String without(GlslTree tree, GlslTree.Declaration declaration,
                                  List<GlslDeclarations.Variable> removed) {
        List<String> others = declaration.declarators().stream()
                .filter(declarator -> removed.stream().noneMatch(variable -> variable.declarator() == declarator))
                .map(declarator -> tree.text(declarator.range()))
                .toList();
        if (others.isEmpty()) return "";
        String head = tree.text(new GlslTree.Range(declaration.range().start(), declaration.type().range().end()));
        return head + " " + String.join(", ", others) + ";";
    }
}
