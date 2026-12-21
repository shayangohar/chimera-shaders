// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * What Colorwheel's patcher serves a program's stages: clrwl_computeFragment, and gtexture and tex as the material's
 * texture whether the program declares them or not.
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
    private static final List<String> TEXTURES = List.of("gtexture", "tex");

    /**
     * Colorwheel's fragment entry, with no Flywheel input or material shader reaching it here: the sample as the
     * colour, full light, no occlusion and no overlay.
     */
    private static final String DEFINITION = "void " + COMPUTE + "(vec4 sampleColor, out vec4 fragColor,"
            + " out vec2 fragLight, out float ao, out vec4 overlayColor) {\n"
            + "    fragColor = sampleColor;\n"
            + "    fragLight = vec2(1.0);\n"
            + "    ao = 1.0;\n"
            + "    overlayColor = vec4(0.0);\n"
            + "}\n";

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

    /** {@code fragment} with clrwl_computeFragment defined, when it calls it. */
    static String withComputeFragment(String fragment) {
        if (fragment == null || !GlslTokenRewriter.containsIdentifier(fragment, COMPUTE)) return fragment;
        return IrisCoreProfile.insertAfterHeader(fragment, DEFINITION);
    }

    /** Colorwheel's other names the stages read, which Chimera does not serve; a pack's own clrwl_ names pass. */
    static Set<String> unservedNames(String... stages) {
        Set<String> names = new TreeSet<>();
        for (String stage : stages) {
            if (stage == null) continue;
            String code = GlslLexer.stripComments(stage);
            NAMES.stream().filter(name -> GlslTokenRewriter.containsIdentifier(code, name)).forEach(names::add);
        }
        return names;
    }
}
