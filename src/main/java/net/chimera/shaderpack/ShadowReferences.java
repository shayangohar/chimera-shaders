// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Keeps the depth a pack compares with a shadow map between 0 and 1. OpenGL does that for a fixed-point map, which
 * Iris's are, but not for a floating-point one, as here: whatever lay past the light's far plane would be in shadow.
 */
final class ShadowReferences {
    /** Those whose second argument has the depth last. */
    private static final Set<String> LOOKUPS = Set.of("texture", "textureLod", "textureOffset", "textureLodOffset",
            "textureGrad", "textureGradOffset");
    /** Those with the depth as an argument of its own, after the coordinate. */
    private static final Set<String> GATHERS = Set.of("textureGather", "textureGatherOffset", "textureGatherOffsets");
    private static final String HELPERS = """
            float chimeraShadowDepth(float depth) { return clamp(depth, 0.0, 1.0); }
            vec3 chimeraShadowDepth(vec3 at) { return vec3(at.xy, clamp(at.z, 0.0, 1.0)); }
            """;

    private ShadowReferences() {
    }

    /** @param samplerTypes the types of the uniform samplers; a function's own parameters are looked up */
    static String clamp(String source, Map<String, String> samplerTypes) {
        if (!GlslTokenRewriter.containsIdentifier(source, "sampler2DShadow")
                && (samplerTypes == null || !samplerTypes.containsValue("sampler2DShadow"))) {
            return source;
        }
        GlslTree tree = GlslTree.parse(source);
        Set<String> own = GlslTokenRewriter.userDefinedFunctions(tree, null);
        List<GlslTree.Edit> edits = new ArrayList<>();
        int first = -1;
        for (GlslTree.External external : tree.externals()) {
            if (!(external instanceof GlslTree.Function function) || function.body() == null) continue;
            for (int token = function.body().range().start(); token < function.body().range().end(); token++) {
                int[] depth = depth(tree, token, own, samplerTypes);
                if (depth == null) continue;
                if (first < 0) first = external.range().start();
                edits.add(new GlslTree.Edit(new GlslTree.Range(depth[0], depth[0]), "chimeraShadowDepth("));
                edits.add(new GlslTree.Edit(new GlslTree.Range(depth[1], depth[1]), ")"));
            }
        }
        if (edits.isEmpty()) return source;
        edits.add(new GlslTree.Edit(new GlslTree.Range(first, first), HELPERS));
        return tree.print(edits);
    }

    /** The argument with the depth, if a comparing lookup is called at {@code token}, without the space round it. */
    private static int[] depth(GlslTree tree, int token, Set<String> own, Map<String, String> samplerTypes) {
        List<GlslLexer.Token> tokens = tree.tokens();
        String name = tokens.get(token).text();
        int place = LOOKUPS.contains(name) ? 1 : GATHERS.contains(name) ? 2 : 0;
        if (place == 0 || own.contains(name) || tokens.get(token).kind() != GlslLexer.Kind.IDENTIFIER) return null;
        int open = GlslLexer.nextSignificant(tokens, token);
        if (open < 0 || !tokens.get(open).symbol("(")) return null;
        int close = GlslLexer.matching(tokens, open, "(", ")");
        if (close < 0) return null;
        List<int[]> arguments = GlslTokenRewriter.argumentRanges(tokens, open + 1, close);
        if (arguments.size() <= place) return null;
        int[] sampler = trimmed(tokens, arguments.get(0));
        if (sampler[1] - sampler[0] != 1) return null;
        String type = GlslTokenRewriter.parameterType(tree, sampler[0]);
        if (type == null && samplerTypes != null) type = samplerTypes.get(tokens.get(sampler[0]).text());
        return "sampler2DShadow".equals(type) ? trimmed(tokens, arguments.get(place)) : null;
    }

    private static int[] trimmed(List<GlslLexer.Token> tokens, int[] range) {
        int start = range[0];
        int end = range[1];
        while (start < end && !tokens.get(start).significant()) start++;
        while (end > start && !tokens.get(end - 1).significant()) end--;
        return new int[]{start, end};
    }
}
