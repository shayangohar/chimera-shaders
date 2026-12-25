// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Serves {@code entityColor} per vertex from the overlay texel UV1 points at, as Iris's EntityPatcher does; one
 * uniform would make every mob flash together. A texelFetch keeps the red tint row from blending with the white
 * flash row.
 */
final class EntityOverlayColor {
    static final String UV_VARYING = "chimeraOverlayUV";
    /** Iris's name for the colour a geometry stage passes on to the fragment stage. */
    private static final String PASSED_ON = "entityColorGS";

    private static final String VERTEX_FETCH = fetch("UV1");
    private static final String FRAGMENT_FETCH = fetch(UV_VARYING);
    /** The primitive's first vertex, as Iris reads entityColor[0]. */
    private static final String GEOMETRY_FETCH = fetch(UV_VARYING + "[0]");
    private static final Pattern UV_READ = Pattern.compile("\\b" + UV_VARYING + "\\b");
    /** entityColor comes out (0, 0, 0, 0). */
    private static final String NO_OVERLAY_TEXEL = "vec4 chimeraOverlayTexel = vec4(0.0, 0.0, 0.0, 1.0);";
    /**
     * The overlay stores how much of the mob shows through, so the tint's strength is one minus alpha; with none,
     * the whole colour is zero.
     */
    private static final String OVERLAY_COLOR =
            "\n    entityColor = vec4(chimeraOverlayTexel.rgb, 1.0 - chimeraOverlayTexel.a);"
                    + "\n    if (entityColor.a == 0.0) entityColor = vec4(0.0);";

    private static final Pattern DECLARATION =
            Pattern.compile("(?m)^[ \\t]*uniform\\s+vec4\\s+entityColor\\s*;");
    private static final Pattern READ = Pattern.compile("\\bentityColor\\b");
    /** Matched with comments masked, so a commented-out main never takes the inserted text. */
    private static final Pattern MAIN =
            Pattern.compile("\\bvoid\\s+main\\s*\\(\\s*(?:void\\s*)?\\)\\s*\\{");

    private EntityOverlayColor() {}

    /**
     * GL's empty texel (0, 0, 0, 1) outside the bound image. Types with no overlay keep UV1 at NO_OVERLAY (0, 10)
     * over a 1x1 stand-in; Vulkan leaves that fetch undefined and NVIDIA reads zero, giving opaque black.
     */
    private static String fetch(String uv) {
        String sampler = PackResourcePlan.OVERLAY_SAMPLER;
        return "vec4 chimeraOverlayTexel = all(lessThan(uvec2(" + uv + "), uvec2(textureSize(" + sampler
                + ", 0)))) ? texelFetch(" + sampler + ", " + uv + ", 0) : vec4(0.0, 0.0, 0.0, 1.0);";
    }

    /** A fragment without {@code uniform vec4 entityColor} is unchanged. */
    static String inject(String fragment) {
        return inject(fragment, FRAGMENT_FETCH, "", "");
    }

    /** A vertex stage reads its own texel; one whose main reaches no read only loses the declaration. */
    static String injectVertex(String vertex) {
        return inject(withoutUnreadDeclaration(vertex), VERTEX_FETCH, "", "");
    }

    /** {@code varyings} are declared just before main, and {@code passOn} runs once entityColor is served. */
    private static String inject(String source, String fetch, String varyings, String passOn) {
        if (!declares(source)) return source;
        String declared = redeclared(source,
                "uniform sampler2D " + PackResourcePlan.OVERLAY_SAMPLER + ";\nvec4 entityColor;");
        Matcher main = MAIN.matcher(GlslLexer.maskComments(declared));
        if (!main.find()) return source;
        return declared.substring(0, main.start()) + varyings + declared.substring(main.start(), main.end())
                + "\n    " + fetch + OVERLAY_COLOR + passOn + declared.substring(main.end());
    }

    /** {@code source} with {@code declaration} in place of its entityColor uniform, however often it declares it. */
    private static String redeclared(String source, String declaration) {
        // match outside comments, at the offsets of the source as written
        Matcher uniform = DECLARATION.matcher(GlslLexer.maskComments(source));
        StringBuilder result = new StringBuilder();
        int kept = 0;
        while (uniform.find()) {
            result.append(source, kept, uniform.start()).append(kept == 0 ? declaration : "");
            kept = uniform.end();
        }
        return result.append(source.substring(kept)).toString();
    }

    record ShadowStages(String vertex, String geometry, String fragment) {}

    /**
     * Shadow entity casters, which Iris patches as it does gbuffers_entities. A running geometry stage fetches the
     * colour for itself and passes it on to a fragment that reads it.
     */
    static ShadowStages injectShadow(String vertex, String geometry, String fragment, boolean geometryRuns) {
        String servedVertex = injectVertex(vertex);
        if (!geometryRuns) {
            String injected = inject(fragment);
            return new ShadowStages(forwardOverlayUv(servedVertex, injected), geometry, injected);
        }
        String servedFragment = withoutUnreadDeclaration(fragment);
        String reader = geometry;
        String varyings = "flat in ivec2 " + UV_VARYING + "[];\n";
        String passOn = "";
        if (declares(servedFragment)) {
            servedFragment = GlslTokenRewriter.replaceIdentifiers(
                    redeclared(servedFragment, "flat in vec4 entityColor;"), Map.of("entityColor", PASSED_ON));
            if (!declares(geometry)) reader = beforeMain(geometry, "uniform vec4 entityColor;\n");
            varyings += "flat out vec4 " + PASSED_ON + ";\n";
            passOn = "\n    " + PASSED_ON + " = entityColor;";
        }
        String injected = inject(reader, GEOMETRY_FETCH, varyings, passOn);
        return new ShadowStages(forwardOverlayUv(servedVertex, injected), injected, servedFragment);
    }

    private static String beforeMain(String source, String declaration) {
        Matcher main = MAIN.matcher(GlslLexer.maskComments(source));
        return main.find() ? source.substring(0, main.start()) + declaration + source.substring(main.start()) : source;
    }

    static String forwardOverlayUv(String vertex, String consumer) {
        if (vertex == null || consumer == null || !UV_READ.matcher(GlslLexer.stripComments(consumer)).find()
                || UV_READ.matcher(GlslLexer.stripComments(vertex)).find()) {
            return vertex;
        }
        Matcher main = MAIN.matcher(GlslLexer.maskComments(vertex));
        if (!main.find()) return vertex;
        return vertex.substring(0, main.start()) + "flat out ivec2 " + UV_VARYING + ";\n"
                + vertex.substring(main.start(), main.end()) + "\n    " + UV_VARYING + " = UV1;"
                + vertex.substring(main.end());
    }

    private static boolean declares(String source) {
        return source != null && DECLARATION.matcher(GlslLexer.maskComments(source)).find();
    }

    /**
     * Iris deletes the uniform from every stage; one kept unread would meet another stage's global in the shared
     * uniform block. A stage whose main reaches a read is unchanged.
     */
    static String withoutUnreadDeclaration(String source) {
        if (source == null) return null;
        String removed = redeclared(source, "");
        if (!READ.matcher(GlslLexer.stripComments(removed)).find()) return removed;
        String pruned = GlslTokenRewriter.removeUnreachableFunctions(removed, GlslResourceUsage.analyze(removed));
        return READ.matcher(GlslLexer.stripComments(pruned)).find() ? source : pruned;
    }

    /**
     * For a layout without UV1, where Iris leaves entityColor zero. These draws bind no overlay, so a fetch would
     * read whatever slot 1 last held.
     */
    static String withoutOverlay(String stage) {
        return stage == null ? null : stage.replace(VERTEX_FETCH, NO_OVERLAY_TEXEL)
                .replace(FRAGMENT_FETCH, NO_OVERLAY_TEXEL).replace(GEOMETRY_FETCH, NO_OVERLAY_TEXEL);
    }
}
