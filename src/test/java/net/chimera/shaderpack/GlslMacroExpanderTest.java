// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Macros expand as a C preprocessor (Iris's JCPP) expands them, before any analysis reads the source. */
final class GlslMacroExpanderTest {
    @Test
    void objectMacrosExpandAndTheirDefinitionsLeaveEmptyLines() {
        assertEquals("#version 120\n\nfloat x = 1.0;\n",
                GlslMacroExpander.expand("#version 120\n#define A 1.0\nfloat x = A;\n"));
    }

    @Test
    void functionMacrosTakeExpandedArgumentsAndRescan() {
        assertEquals("\n\nfloat y = ((2.0 + 1.0)*(2.0 + 1.0));\n", GlslMacroExpander.expand(
                "#define SQ(x) ((x)*(x))\n#define TWO 2.0\nfloat y = SQ(TWO + 1.0);\n"));
        assertEquals("\nint a = foo + 1;\n", GlslMacroExpander.expand("#define foo foo + 1\nint a = foo;\n"),
                "a macro never expands inside its own expansion");
    }

    @Test
    void undefAndRedefinitionHoldFromTheirLine() {
        assertEquals("\nint a = 1;\n\n\nint b = 2;\n", GlslMacroExpander.expand(
                "#define V 1\nint a = V;\n#undef V\n#define V 2\nint b = V;\n"));
    }

    /** A chained sampler alias and a macro's body expand where they are used. */
    @Test
    void samplerMacroAliases() {
        String aliased = GlslMacroExpander.expand("""
                uniform sampler2D colortex5;
                #define rec709_to_working_color rec709_to_rec2020
                #define SRC_SAMPLER colortex5
                #define LUT SRC_SAMPLER
                #define SAMPLE(uv) texture(SRC_SAMPLER, uv)
                vec4 a = texture(SRC_SAMPLER, vec2(0.0)) + texture(LUT, vec2(0.0)) + SAMPLE(vec2(1.0));
                vec3 c = rec709_to_working_color[0];
                """);
        assertTrue(!aliased.contains("SRC_SAMPLER") && !aliased.contains("#define")
                        && aliased.contains("vec4 a = texture(colortex5, vec2(0.0)) + texture(colortex5, vec2(0.0))"
                                + " + texture(colortex5, vec2(1.0));")
                        && aliased.contains("vec3 c = rec709_to_rec2020[0];"),
                "sampler alias expansion:\n" + aliased);
    }

    @Test
    void aCallAcrossLinesKeepsTheLineCount() {
        String source = "#define ADD(a, b) a + b\nfloat c = ADD(1.0,\n  2.0);\nfloat d;\n";
        String expanded = GlslMacroExpander.expand(source);
        assertTrue(expanded.contains("float c = 1.0 + 2.0"), expanded);
        assertEquals(source.lines().count(), expanded.lines().count(), expanded);
    }

    @Test
    void pastingNamesAndCommentsAndNonCalls() {
        assertEquals("\nint myVar = 1;\n",
                GlslMacroExpander.expand("#define CAT(a, b) a ## b\nint CAT(my, Var) = 1;\n"));
        assertEquals("\nfloat f = 1.0;\n", GlslMacroExpander.expand("#define f(x) x\nfloat f = 1.0;\n"),
                "a function-like name without a call stays");
        assertEquals("\n// A here\n/* A */ int a = 1;\n",
                GlslMacroExpander.expand("#define A 1\n// A here\n/* A */ int a = A;\n"));
        assertEquals("\nint a = 2 - -1;\n", GlslMacroExpander.expand("#define NEG -1\nint a = 2 -NEG;\n"),
                "tokens that would merge stay apart");
        assertEquals("\nfloat x = F(1);\n", GlslMacroExpander.expand("#define F(a, b) a\nfloat x = F(1);\n"),
                "a call with the wrong argument count stays for the compiler to report");
    }

    /**
     * A name pasted onto a call's parenthesis ({@code _to_ ## b ##(x)}) is not one token; JCPP lexes it
     * again, and the rescan expands the pasted name as a call.
     */
    @Test
    void aPasteThatIsNotOneTokenIsLexedAgain() {
        assertEquals("\n\n\nvec3 c = srgbToWork(t);\n", GlslMacroExpander.expand("""
                #define CONVERT(a, b, x) colors_ ## a ## _to_ ## b ##(x)
                #define colors_1_to_8(x) srgbToWork(x)
                #define WORK 8
                vec3 c = CONVERT(1, 8, t);
                """));
    }

    /** A #define inside a block comment is text to JCPP. */
    @Test
    void aDirectiveInsideABlockCommentIsText() {
        String source = "#version 120\n/*\n#define FEATURE -> feature is enabled\n*/\n"
                + "#ifdef FEATURE\nfloat on;\n#else\nfloat off;\n#endif\n";
        ShaderSourcePreprocessor.Result result = ShaderSourcePreprocessor.prepare(
                Path.of("."), null, source);
        assertTrue(result.successful() && result.source().contains("float off;")
                && !result.source().contains("float on;"), result.source());
        assertTrue(result.source().contains("#define FEATURE -> feature is enabled"), "the comment stays as written");
    }

    /**
     * Super Duper Vanilla 1.3.9 names each dimension's settings by pasting: WORLD_LIGHT is W_SYM(_LIGHT), which
     * becomes WORLD0_LIGHT. JCPP expands a function-like macro in a condition as it does anywhere else.
     */
    @Test
    void pastedSettingsSelectBranches() {
        String source = """
                #version 120
                #define _MACRO_CONCAT(prefix, suffix) prefix##suffix
                #define MACRO_CONCAT(prefix, suffix) _MACRO_CONCAT(prefix, suffix)
                #define W_SYM(suffix) MACRO_CONCAT(WORLD_PREFIX, suffix)
                #define WORLD_PREFIX WORLD0
                #define WORLD0_LIGHT 1
                #define WORLD0_WEATHER 0
                #define WORLD_LIGHT W_SYM(_LIGHT)
                #define WORLD_WEATHER W_SYM(_WEATHER)
                #define SHADOW_MAPPING
                #if WORLD_LIGHT == 1 && defined SHADOW_MAPPING
                float lit;
                #endif
                #if WORLD_WEATHER == 1
                float rain;
                #endif
                """;
        ShaderSourcePreprocessor.Result result = ShaderSourcePreprocessor.prepare(Path.of("."), null, source);
        assertTrue(result.successful() && result.source().contains("float lit;")
                && !result.source().contains("float rain;"), result.deviations() + "\n" + result.source());
    }

    @Test
    void conditionsPasteAndExpandAsJcppDoes() {
        Map<String, String> macros = Map.of(
                "PASTE", "PASTE(a, b) a##b",
                "CONCAT", "CONCAT(a, b) PASTE(a, b)",
                "PREFIX", "WORLD0",
                "WORLD0_LIGHT", "1",
                "NAME", "UNDEFINED_NAME",
                "ZERO", "0",
                "HAS_ZERO", "defined ZERO");
        assertTrue(PreprocessorExpression.evaluate("CONCAT(PREFIX, _LIGHT) == 1", macros),
                "an argument expands before it is passed on");
        assertFalse(PreprocessorExpression.evaluate("PASTE(PREFIX, _LIGHT)", macros),
                "an operand of ## is pasted as written: PREFIX_LIGHT is undefined");
        assertFalse(PreprocessorExpression.evaluate("PASTE", macros), "a function-like name with no call reads 0");
        assertTrue(PreprocessorExpression.evaluate("defined NAME && defined(NAME)", macros),
                "the name after defined is read as written");
        assertTrue(PreprocessorExpression.evaluate("HAS_ZERO", macros),
                "so is the name after a defined that an expansion makes");
    }

    @Test
    void otherDirectivesStayAsWritten() {
        assertEquals("#version 330 core\n#extension GL_ARB_shader_texture_lod : enable\n\nint a = 3;\n",
                GlslMacroExpander.expand("#version 330 core\n#extension GL_ARB_shader_texture_lod : enable\n"
                        + "#define N 3\nint a = N;\n"));
    }
}
