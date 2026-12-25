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

    private static String words(String source) {
        return source.replaceAll("\\s+", " ").replace("( ", "(").strip();
    }
}
