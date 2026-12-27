// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What Colorwheel's patcher serves a program's stages: gtexture and tex, declared or not, the ids of the part's owner,
 * and in the fragment stage clrwl_computeFragment and Flywheel's values, which ShaderAssembly.packColorwheel puts in
 * front of it.
 */
final class ColorwheelStages {
    static final String COMPUTE = "clrwl_computeFragment";
    /** What else Colorwheel 1.3.3 gives a pack's stages: Flywheel's inputs, matrices and material hooks. */
    private static final List<String> NAMES = List.of("clrwl_cameraPos", "clrwl_computeDiscard", "clrwl_debugIds",
            "clrwl_diffuse", "clrwl_diffuseFromLightDirections", "clrwl_diffuseNether", "clrwl_distance",
            "clrwl_getDebugColor", "clrwl_materialFragment", "clrwl_normal", "clrwl_overlayColor",
            "clrwl_projection", "clrwl_projectionInverse", "clrwl_projectionPrev", "clrwl_renderOrigin",
            "clrwl_shaderLight", "clrwl_vertexColor", "clrwl_vertexEntity", "clrwl_vertexLight", "clrwl_vertexMidMesh",
            "clrwl_vertexMidTexCoord", "clrwl_vertexNormal", "clrwl_vertexOverlay", "clrwl_vertexPos",
            "clrwl_vertexTangent", "clrwl_vertexTexCoord", "clrwl_view", "clrwl_viewInverse", "clrwl_viewPrev",
            "clrwl_viewProjection", "clrwl_viewProjectionInverse", "clrwl_viewProjectionPrev");
    private static final Set<String> FRAGMENT_NAMES = Set.of("clrwl_computeDiscard", "clrwl_distance",
            "clrwl_materialFragment", "clrwl_overlayColor", "clrwl_shaderLight", "clrwl_vertexColor",
            "clrwl_vertexLight", "clrwl_vertexNormal", "clrwl_vertexOverlay", "clrwl_vertexPos", "clrwl_vertexTangent",
            "clrwl_vertexTexCoord");
    /** The camera in the space of gl_Vertex, which Chimera gives a vertex stage relative to it. */
    private static final String CAMERA = "clrwl_cameraPos";
    private static final List<String> TEXTURES = List.of("gtexture", "tex");
    /**
     * The overlay as the program's own sampler. Planning drops a sampler main never reads, so main reads its size
     * into a global nothing else reads, which the compiler drops instead.
     */
    private static final String OVERLAY = "uniform sampler2D " + PackResourcePlan.OVERLAY_SAMPLER + ";\n"
            + "ivec2 chimeraOverlaySize;\n";
    /** The part's entityId and blockEntityId, in the draw's values (InstancedDraw). */
    private static final String IDS = "chimeraVisualIds";
    private static final String NEUTRAL_IDS = "#ifndef _CHIMERA_COLORWHEEL\nconst ivec2 " + IDS
            + " = ivec2(-1);\n#endif\n";
    private static final Pattern OVERLAY_COLOUR = Pattern.compile("(?m)^[ \\t]*uniform\\s+vec4\\s+entityColor\\s*;");
    private static final String OVERLAY_READ = "\n    chimeraOverlaySize = textureSize("
            + PackResourcePlan.OVERLAY_SAMPLER + ", 0);";
    private static final Pattern MAIN = Pattern.compile("\\bvoid\\s+main\\s*\\(\\s*(?:void\\s*)?\\)\\s*\\{");
    private static final Pattern OVERLAY_DECLARATION = Pattern.compile(
            "(?m)^.*\\buniform\\s+sampler2D\\s+" + PackResourcePlan.OVERLAY_SAMPLER + "\\s*;[^\\n]*\\n");
    /** The overlay texel the Flywheel backend's clrwl_computeFragment reads: GL's empty one outside the image. */
    private static final String OVERLAY_TEXEL = "vec4 chimeraOverlayAt(ivec2 uv) {\n"
            + "    return all(lessThan(uvec2(uv), uvec2(textureSize(" + PackResourcePlan.OVERLAY_SAMPLER + ", 0))))\n"
            + "            ? texelFetch(" + PackResourcePlan.OVERLAY_SAMPLER + ", uv, 0) : vec4(0.0, 0.0, 0.0, 1.0);\n"
            + "}\n";
    /** Flywheel's values under Colorwheel's names, then neutral ones for a fragment stage compiled alone. */
    private static final String SERVED = """
            #define clrwl_vertexPos flw_vertexPos
            #define clrwl_vertexColor flw_vertexColor
            #define clrwl_vertexTexCoord flw_vertexTexCoord
            #define clrwl_vertexOverlay flw_vertexOverlay
            #define clrwl_vertexLight flw_vertexLight
            #define clrwl_vertexNormal flw_vertexNormal
            #define clrwl_distance flw_distance
            #ifndef _CHIMERA_COLORWHEEL
            vec4 flw_vertexPos = vec4(0.0, 0.0, 0.0, 1.0);
            vec4 flw_vertexColor = vec4(1.0);
            vec2 flw_vertexTexCoord = vec2(0.0);
            ivec2 flw_vertexOverlay = ivec2(0, 10);
            vec2 flw_vertexLight = vec2(1.0);
            vec3 flw_vertexNormal = vec3(0.0, 1.0, 0.0);
            vec4 clrwl_vertexTangent = vec4(1.0, 0.0, 0.0, 1.0);
            float flw_distance = 0.0;
            vec4 clrwl_overlayColor = vec4(0.0);
            void clrwl_materialFragment() {}
            void clrwl_shaderLight() {}
            void clrwl_computeDiscard(vec4 color) {}
            void clrwl_computeFragment(vec4 sampleColor, out vec4 fragColor, out vec2 fragLight, out float ao,
                                       out vec4 overlayColor) {
                fragColor = sampleColor * flw_vertexColor;
                fragLight = flw_vertexLight;
                ao = 1.0;
                overlayColor = clrwl_overlayColor;
            }
            #endif
            """;

    private ColorwheelStages() {}

    /** {@code stage} declaring the material texture names it reads undeclared. */
    static String withTextures(String stage) {
        if (stage == null) return null;
        List<String> declared = InterfacePlanner.scanDeclaredSamplerNames(GlslLexer.stripComments(stage));
        StringBuilder declarations = new StringBuilder();
        for (String texture : TEXTURES) {
            if (!declared.contains(texture) && GlslTokenRewriter.containsIdentifier(stage, texture)) {
                declarations.append("uniform sampler2D ").append(texture).append(";\n");
            }
        }
        return declarations.isEmpty() ? stage : IrisCoreProfile.insertAfterHeader(stage, declarations.toString());
    }

    /** {@code stage} reading the ids of the part's owner for entityId and blockEntityId. */
    static String withIds(String stage) {
        return IrisCoreProfile.withIdentities(stage, IDS + ".x", IDS + ".y");
    }

    /** A converted stage, whose ids are -1 when it is compiled alone. */
    static String servedIds(String stage) {
        return stage == null || !GlslTokenRewriter.containsIdentifier(stage, IDS) ? stage
                : IrisCoreProfile.insertAfterHeader(stage, NEUTRAL_IDS);
    }

    /**
     * {@code fragment} with the overlay sampler, planned as the program's own, and entityColor read as the overlay's
     * colour; one with no main is unchanged.
     */
    static String withOverlay(String fragment) {
        if (fragment == null) return null;
        if (OVERLAY_COLOUR.matcher(fragment).find()) {
            fragment = GlslScopedReferences.replace(OVERLAY_COLOUR.matcher(fragment).replaceAll(""),
                    Map.of("entityColor", "clrwl_overlayColor"));
        }
        Matcher main = MAIN.matcher(GlslLexer.maskComments(fragment));
        if (!main.find()) return fragment;
        String read = fragment.substring(0, main.end()) + OVERLAY_READ + fragment.substring(main.end());
        return IrisCoreProfile.insertAfterHeader(read, OVERLAY);
    }

    /**
     * A converted fragment stage with Flywheel's values and clrwl_computeFragment served, and the overlay texel
     * after the overlay sampler's declaration.
     *
     * @throws IllegalStateException when the stage does not declare the overlay sampler
     */
    static String served(String fragment) {
        if (fragment == null) return null;
        Matcher overlay = OVERLAY_DECLARATION.matcher(fragment);
        if (!overlay.find()) throw new IllegalStateException("no " + PackResourcePlan.OVERLAY_SAMPLER + " declared");
        String read = fragment.substring(0, overlay.end()) + OVERLAY_TEXEL + fragment.substring(overlay.end());
        return IrisCoreProfile.insertAfterHeader(read, SERVED);
    }

    /** A converted vertex stage with the camera's place served. */
    static String servedCamera(String vertex) {
        return vertex == null || !GlslTokenRewriter.containsIdentifier(vertex, CAMERA) ? vertex
                : IrisCoreProfile.insertAfterHeader(vertex, "const vec3 " + CAMERA + " = vec3(0.0);\n");
    }

    /** Colorwheel's other names the stages read, which Chimera does not serve; a pack's own clrwl_ names pass. */
    static Set<String> unservedNames(String vertex, String geometry, String fragment) {
        Set<String> names = new TreeSet<>();
        for (String name : NAMES) {
            if (!name.equals(CAMERA) && GlslTokenRewriter.containsIdentifier(vertex, name)
                    || GlslTokenRewriter.containsIdentifier(geometry, name)
                    || !FRAGMENT_NAMES.contains(name) && GlslTokenRewriter.containsIdentifier(fragment, name)) {
                names.add(name);
            }
        }
        return names;
    }
}
