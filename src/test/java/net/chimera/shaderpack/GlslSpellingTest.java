// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/** Every way GLSL spells a thing reaches the converters as one. */
final class GlslSpellingTest {
    @Test
    void oneSpellingForEach() {
        String authored = """
                #version 330 compatibility
                precision highp float;
                uniform highp mat4x4 gbufferModelView;
                uniform lowp float viewWidth, viewHeight;
                attribute vec4 mc_Entity, at_tangent;
                const vec3 SUN = gbufferModelView[0].xyz;
                const int COUNT = 2;
                float half(mediump float value) { return value * 0.5; }
                void main( void ) { gl_Position = ftransform(); }
                """;
        String plain = """
                #version 330 compatibility
                uniform mat4 gbufferModelView;
                uniform float viewWidth;
                uniform float viewHeight;
                attribute vec4 mc_Entity;
                attribute vec4 at_tangent;
                vec3 SUN = gbufferModelView[0].xyz;
                const int COUNT = 2;
                float half(float value) { return value * 0.5; }
                void main( ) { gl_Position = ftransform(); }
                """;
        assertEquals(words(plain), words(GlslSpelling.plain(authored)));
    }

    /**
     * Many readers find a declaration by its line, so each has one to itself; a line comment may still end it. Of the
     * comments inside one, a target directive stays, as Iris finds it anywhere.
     */
    @Test
    void eachDeclarationHasItsLine() {
        assertEquals("""
                uniform sampler2D colortex0;
                 /* scene */
                /* time */\s
                uniform   float frameTimeCounter; // seconds
                uniform float viewWidth;
                uniform float viewHeight;
                float unread;\s
                attribute vec4 mc_Entity;
                /* DRAWBUFFERS:0 */
                in vec2  corner[];
                /* RENDERTARGETS: 5,2 */
                layout(location = 0)   out   vec4 scene;
                uniform float weights[2] = float[2](1.0, 2.0);
                """, GlslSpelling.plain("""
                uniform sampler2D colortex0; /* scene */
                /* time */ uniform /* in */ float frameTimeCounter; // seconds
                uniform float /* pixels */ viewWidth, // across
                        viewHeight;
                float unread; attribute vec4 mc_Entity;/* DRAWBUFFERS:0 */
                in vec2 [] corner;
                layout(location = 0) /* RENDERTARGETS: 5,2 */ out /* scene */ vec4 scene;
                uniform float[2] weights = float[2](1.0, 2.0);
                """));
    }

    /** GL lets a constant take the draw's own values, and Vulkan GLSL only those the compiler knows. */
    @Test
    void aConstantOfTheDrawsValuesIsNone() {
        assertEquals(words("""
                vec3 FOG = gl_Fog.color.rgb;
                vec3 DIM = FOG * 0.5;
                const int TARGETS = gl_MaxDrawBuffers;
                const ivec2 GROUP = ivec2(gl_WorkGroupSize.xy);
                """), words(GlslSpelling.plain("""
                const vec3 FOG = gl_Fog.color.rgb;
                const vec3 DIM = FOG * 0.5;
                const int TARGETS = gl_MaxDrawBuffers;
                const ivec2 GROUP = ivec2(gl_WorkGroupSize.xy);
                """)));
    }

    /** A return type, a call and names that only contain the words stay. */
    @Test
    void plainSourceStaysAsWritten() {
        String source = """
                uniform mat2x3 skew;
                uniform float highpass;
                void helper(float voided) {}
                void main() { helper(highpass); }
                """;
        assertSame(source, GlslSpelling.plain(source));
    }

    @Test
    void aSourceItCannotReadStaysAsWritten() {
        String source = "uniform highp float a, b;\n/* never closed";
        assertSame(source, GlslSpelling.plain(source));
    }

    private static String words(String source) {
        return source.replaceAll("\\s+", " ").replace("( ", "(").strip();
    }
}
