// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Every lookup that compares with a shadow map does so with a depth between 0 and 1, and no other changes. */
final class ShadowReferencesTest {
    private static final Map<String, String> SAMPLERS = Map.of("shadow", "sampler2DShadow", "plain", "sampler2D");

    private static String body(String statements) {
        return """
                #version 450
                #extension GL_ARB_shading_language_include : enable
                layout(binding = 0) uniform sampler2DShadow shadow;
                layout(binding = 1) uniform sampler2D plain;
                layout(location = 0) in vec3 at;
                layout(location = 0) out vec4 colour;
                float helper(sampler2DShadow map, vec3 p) { return texture( map , p.xyz ); }
                void main() {
                    %s
                }
                """.formatted(statements);
    }

    private static String clamped(String statement) {
        String converted = ShadowReferences.clamp(body(statement), SAMPLERS);
        assertNull(PackCompileTest.compile(converted, false), converted);
        assertTrue(converted.contains("return texture( map , chimeraShadowDepth(p.xyz) );"), converted);
        assertEquals(1, converted.split("vec3 chimeraShadowDepth\\(vec3 at\\)", -1).length - 1, "one helper");
        return converted;
    }

    @Test
    void eachComparingLookupIsClamped() {
        for (String[] call : new String[][]{
                {"texture(shadow, at)", "texture(shadow, chimeraShadowDepth(at))"},
                {"texture(shadow, vec3(at.xy, at.z), 0.5)",
                        "texture(shadow, chimeraShadowDepth(vec3(at.xy, at.z)), 0.5)"},
                {"textureLod(shadow, at, 0.0)", "textureLod(shadow, chimeraShadowDepth(at), 0.0)"},
                {"textureOffset(shadow, at, ivec2(1))", "textureOffset(shadow, chimeraShadowDepth(at), ivec2(1))"},
                {"textureGrad(shadow, at, at.xy, at.xy)",
                        "textureGrad(shadow, chimeraShadowDepth(at), at.xy, at.xy)"},
                {"textureGather(shadow, at.xy, at.z).x", "textureGather(shadow, at.xy, chimeraShadowDepth(at.z)).x"},
                {"textureGatherOffset(shadow, at.xy, at.z, ivec2(1)).x",
                        "textureGatherOffset(shadow, at.xy, chimeraShadowDepth(at.z), ivec2(1)).x"}}) {
            assertTrue(clamped("colour = vec4(" + call[0] + ");").contains(call[1]), call[0]);
        }
    }

    @Test
    void aLookupInsideAnotherIsClampedToo() {
        assertTrue(clamped("colour = vec4(texture(shadow, vec3(at.xy, texture(shadow, at))));").contains(
                "texture(shadow, chimeraShadowDepth(vec3(at.xy, texture(shadow, chimeraShadowDepth(at)))))"));
    }

    @Test
    void otherLookupsStay() {
        String plain = "colour = texture(plain, at.xy) + textureGather(plain, at.xy, 1)"
                + " + texelFetch(plain, ivec2(0), 0);";
        assertTrue(clamped(plain).contains(plain));
        String source = "uniform sampler2D plain;\nvoid main() { gl_FragColor = texture(plain, vec2(0.0)); }\n";
        assertEquals(source, ShadowReferences.clamp(source, SAMPLERS));
    }

    /** Terrain vertex, geometry and tessellation stages bind their samplers in a step of their own. */
    @Test
    void stagesBeforeTheFragmentAreClamped() {
        String source = "uniform sampler2DShadow shadowtex0;\nvoid main() {"
                + " gl_Position = vec4(texture(shadowtex0, vec3(2.0))); }\n";
        String bound = TerrainVertexBridge.rewriteModernTerrainSamplers(source,
                InterfacePlanner.planPrepared(source, UniformRegistry.Stage.GEOMETRY), false);
        assertTrue(bound.contains("texture(shadowtex0, chimeraShadowDepth(vec3(2.0)))"), bound);
    }

    /** A pack's own function of that name is called as it is, and clamps where it looks up itself. */
    @Test
    void aPacksOwnFunctionStays() {
        String source = "uniform sampler2DShadow shadow;\nfloat textureLod(sampler2DShadow map, vec3 p) {"
                + " return texture(map, p); }\nvoid main() { gl_FragColor = vec4(textureLod(shadow, vec3(2.0))); }\n";
        String converted = ShadowReferences.clamp(source, SAMPLERS);
        assertTrue(converted.contains("return texture(map, chimeraShadowDepth(p));")
                && converted.contains("vec4(textureLod(shadow, vec3(2.0)))"), converted);
    }
}
