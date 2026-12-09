// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A copy of a vertex stage that puts each vertex where last frame's time put it, for DLSS's motion of what a pack
 * animates: swaying plants and leaves, waves. Every function and plain global gets a copy whose reads of
 * frameTimeCounter take last frame's value and whose writes to outputs and gl_Position stay in private globals.
 * Run after the authored main, it leaves everything the stage outputs alone; the compiler keeps only what reaches
 * {@link #POSITION}.
 */
final class PreviousFrameCopy {
    static final String TIME = "frameTimeCounter";
    /** Where the copy leaves gl_Position. */
    static final String POSITION = "chimeraPreviousPosition";
    private static final String POINT_SIZE = "chimeraPreviousPointSize";
    private static final String SUFFIX = "_chimeraPrevious";
    /** Built-in outputs with no private stand-in. */
    private static final Set<String> UNCOPIED_OUTPUTS = Set.of("gl_ClipDistance", "gl_CullDistance", "gl_Layer",
            "gl_ViewportIndex");
    private static final Set<String> STORAGE_QUALIFIERS = Set.of("in", "attribute", "uniform", "buffer", "shared",
            "const", "out", "varying");

    /** What a file-scope name is to the copy. */
    private enum Kind {
        /** A global the copy keeps its own of. */
        PLAIN,
        /** An output the copy writes to its own global. */
        OUTPUT,
        /** The time, which the copy reads as last frame's. */
        TIME,
        /** A buffer the stage may write, which a second run would write twice. */
        STORAGE
    }

    private PreviousFrameCopy() {}

    /** The name of {@code function}'s copy. */
    static String entry(String function) {
        return function + SUFFIX;
    }

    /** Whether {@code vertex} reads frameTimeCounter anywhere main reaches, but where it declares it. */
    static boolean animates(String vertex) {
        if (vertex == null || !GlslTokenRewriter.containsIdentifier(vertex, TIME)) return false;
        GlslTree tree = GlslTree.parse(GlslTokenRewriter.removeUnreachableFunctions(vertex,
                GlslResourceUsage.analyze(vertex)));
        Map<Integer, Kind> kinds = kinds(tree);
        boolean[] directive = tree.directiveTokens();
        for (int token = 0; token < tree.tokens().size(); token++) {
            if (directive[token] || kinds.containsKey(token) || !tree.text(token).equals(TIME)) continue;
            if (kindOf(tree, token, kinds) == Kind.TIME) return true;
        }
        return false;
    }

    /**
     * {@code vertex} with each function and plain global followed by its copy, the copies' reads of the time
     * reading {@code previousTime}.
     *
     * @throws IllegalArgumentException when a second run could change what the stage does: it writes storage or a
     *     built-in output with no stand-in, or declares a struct with a variable at once
     */
    static String copy(String vertex, String previousTime) {
        GlslTree tree = GlslTree.parse(vertex);
        Map<Integer, Kind> kinds = kinds(tree);
        Set<String> functions = new HashSet<>();
        for (GlslTree.External external : tree.externals()) {
            if (external instanceof GlslTree.Function function && !tree.text(function.name()).equals("main")) {
                functions.add(tree.text(function.name()));
            }
        }
        Copier copier = new Copier(tree, tree.directiveTokens(), kinds, functions, previousTime);
        List<GlslTree.Edit> edits = new ArrayList<>();
        for (GlslTree.External external : tree.externals()) {
            String copy = switch (external) {
                case GlslTree.Function function when functions.contains(tree.text(function.name())) ->
                        copier.text(function.range());
                case GlslTree.Declaration declaration when kindOf(declaration, kinds) == Kind.PLAIN -> {
                    if (declaration.type().struct() != null) {
                        throw new IllegalArgumentException("a global declares its struct type");
                    }
                    yield copier.text(declaration.range());
                }
                case GlslTree.Declaration declaration when kindOf(declaration, kinds) == Kind.OUTPUT ->
                        privateOutputs(tree, declaration);
                case GlslTree.InterfaceBlock block when qualifiers(tree, block.qualifiers()).contains("out") ->
                        throw new IllegalArgumentException("it writes an output block");
                default -> null;
            };
            if (copy == null) continue;
            int after = external.range().end();
            edits.add(new GlslTree.Edit(new GlslTree.Range(after, after), "\n" + copy));
        }
        return LegacyGlslConverter.insertAfterFirstLine(tree.print(edits),
                "vec4 " + POSITION + ";\nfloat " + POINT_SIZE + ";\n");
    }

    /** The kind of each file-scope declarator the copy treats apart, by its name token. */
    private static Map<Integer, Kind> kinds(GlslTree tree) {
        Map<Integer, Kind> kinds = new HashMap<>();
        for (GlslTree.External external : tree.externals()) {
            if (external instanceof GlslTree.Declaration declaration) {
                Set<String> qualifiers = qualifiers(tree, declaration.qualifiers());
                Kind kind = declaration.type() == null ? null
                        : qualifiers.contains("out") || qualifiers.contains("varying") ? Kind.OUTPUT
                        : qualifiers.stream().noneMatch(STORAGE_QUALIFIERS::contains) ? Kind.PLAIN : null;
                put(tree, declaration.declarators(), kind, qualifiers.contains("uniform"), kinds);
            } else if (external instanceof GlslTree.InterfaceBlock block) {
                Set<String> qualifiers = qualifiers(tree, block.qualifiers());
                Kind kind = qualifiers.contains("buffer") && !qualifiers.contains("readonly") ? Kind.STORAGE : null;
                put(tree, block.instances(), kind, false, kinds);
                block.members().forEach(member ->
                        put(tree, member.declarators(), kind, qualifiers.contains("uniform"), kinds));
            }
        }
        return kinds;
    }

    /** Files {@code declarators} as {@code kind}, but the time as such where {@code uniform}. */
    private static void put(GlslTree tree, List<GlslTree.Declarator> declarators, Kind kind, boolean uniform,
                            Map<Integer, Kind> kinds) {
        for (GlslTree.Declarator declarator : declarators) {
            boolean time = uniform && tree.text(declarator.name()).equals(TIME);
            if (time || kind != null) kinds.put(declarator.name(), time ? Kind.TIME : kind);
        }
    }

    private static Set<String> qualifiers(GlslTree tree, List<GlslTree.Qualifier> qualifiers) {
        Set<String> names = new HashSet<>();
        qualifiers.forEach(qualifier -> names.add(tree.text(qualifier.keyword())));
        return names;
    }

    /** The kind a declaration's variables share, or null. */
    private static Kind kindOf(GlslTree.Declaration declaration, Map<Integer, Kind> kinds) {
        return declaration.declarators().isEmpty() ? null : kinds.get(declaration.declarators().get(0).name());
    }

    /** The kind of the file-scope variable the identifier at {@code token} names, or null. */
    private static Kind kindOf(GlslTree tree, int token, Map<Integer, Kind> kinds) {
        GlslTree.Binding binding = tree.resolve(token);
        return binding != null && binding.node() instanceof GlslTree.Declarator declarator
                ? kinds.get(declarator.name()) : null;
    }

    /** A private global for each of an output declaration's variables, without its qualifiers. */
    private static String privateOutputs(GlslTree tree, GlslTree.Declaration declaration) {
        StringBuilder text = new StringBuilder(tree.text(declaration.type().range())).append(' ');
        for (int index = 0; index < declaration.declarators().size(); index++) {
            GlslTree.Declarator declarator = declaration.declarators().get(index);
            if (index > 0) text.append(", ");
            text.append(tree.text(declarator.name())).append(SUFFIX);
            declarator.arrays().forEach(array -> text.append(tree.text(array)));
        }
        return text.append(';').toString();
    }

    /** Prints ranges of the source as the copy reads them. */
    private record Copier(GlslTree tree, boolean[] directive, Map<Integer, Kind> kinds, Set<String> functions,
                          String previousTime) {
        String text(GlslTree.Range range) {
            StringBuilder text = new StringBuilder();
            for (int token = range.start(); token < range.end(); token++) {
                String replacement = directive[token] ? null : replacement(token);
                text.append(replacement == null ? tree.text(token) : replacement);
            }
            return text.toString();
        }

        private String replacement(int token) {
            if (tree.tokens().get(token).kind() != GlslLexer.Kind.IDENTIFIER) return null;
            String name = tree.text(token);
            String builtIn = builtIn(name);
            if (builtIn != null) return builtIn;
            GlslTree.Binding binding = tree.resolve(token);
            if (binding == null) return null;
            if (binding.node() instanceof GlslTree.Function) return functions.contains(name) ? entry(name) : null;
            Kind kind = binding.node() instanceof GlslTree.Declarator declarator
                    ? kinds.get(declarator.name()) : null;
            if (kind == null) return null;
            return switch (kind) {
                case PLAIN, OUTPUT -> name + SUFFIX;
                case TIME -> previousTime;
                case STORAGE -> throw new IllegalArgumentException("it writes storage");
            };
        }

        /** The copy's stand-in for a built-in output, or null for any other name. */
        private static String builtIn(String name) {
            if (name.equals("gl_Position")) return POSITION;
            if (name.equals("gl_PointSize")) return POINT_SIZE;
            if (UNCOPIED_OUTPUTS.contains(name)) throw new IllegalArgumentException("it writes " + name);
            if (name.equals("imageStore") || name.startsWith("imageAtomic") || name.startsWith("atomic")) {
                throw new IllegalArgumentException("it writes storage");
            }
            return null;
        }
    }
}
