// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Writes what GLSL lets an author write several ways in one way, before anything reads the source: every pass after
 * the preprocessor then knows a single form.
 */
final class GlslSpelling {
    private static final Map<String, String> SQUARE_MATRICES = Map.of("mat2x2", "mat2", "mat3x3", "mat3",
            "mat4x4", "mat4");
    /** Desktop GL gives these no meaning, while glslang marks a value with the lower two as inexact. */
    private static final Set<String> PRECISIONS = Set.of("lowp", "mediump", "highp");

    private GlslSpelling() {}

    /**
     * {@code source} with {@code matN} for a uniform's {@code matNxN}, {@code main()} for {@code main(void)}, no
     * precision words, one name to each uniform or stage input and output declaration, and no {@code const} on a
     * global that is not constant.
     */
    static String plain(String source) {
        String plain = source;
        try {
            plain = plainTokens(source);
            return GlslTokenRewriter.relaxNonConstantGlobals(GlslTokenRewriter.splitInterfaceDeclarators(plain));
        } catch (IllegalArgumentException unreadable) {
            // whichever pass needs its structure reports it
            return plain;
        }
    }

    private static String plainTokens(String source) {
        List<GlslLexer.Token> tokens = new ArrayList<>(GlslLexer.lex(source));
        boolean changed = false;
        for (int index = 0; index < tokens.size(); index++) {
            String word = tokens.get(index).kind() == GlslLexer.Kind.IDENTIFIER ? tokens.get(index).text() : "";
            if (word.equals("precision")) {
                changed |= dropPrecisionStatement(tokens, index);
            } else if (PRECISIONS.contains(word) || word.equals("void") && isEmptyParameterList(tokens, index)) {
                changed |= drop(tokens, index);
            } else if (word.equals("uniform")) {
                changed |= shortenMatrix(tokens, index);
            }
        }
        return changed ? GlslLexer.render(tokens) : source;
    }

    private static boolean drop(List<GlslLexer.Token> tokens, int index) {
        tokens.set(index, new GlslLexer.Token(GlslLexer.Kind.TRIVIA, ""));
        return true;
    }

    /** Drops {@code precision highp float;}. */
    private static boolean dropPrecisionStatement(List<GlslLexer.Token> tokens, int index) {
        int precision = GlslLexer.nextSignificant(tokens, index);
        if (precision < 0 || !PRECISIONS.contains(tokens.get(precision).text())) return false;
        for (int at = index; at < tokens.size(); at++) {
            boolean end = tokens.get(at).symbol(";");
            if (tokens.get(at).significant()) drop(tokens, at);
            if (end) break;
        }
        return true;
    }

    private static boolean isEmptyParameterList(List<GlslLexer.Token> tokens, int index) {
        int open = GlslLexer.previousSignificant(tokens, index);
        int close = GlslLexer.nextSignificant(tokens, index);
        return open >= 0 && close >= 0 && tokens.get(open).symbol("(") && tokens.get(close).symbol(")");
    }

    private static boolean shortenMatrix(List<GlslLexer.Token> tokens, int uniform) {
        int type = GlslLexer.nextSignificant(tokens, uniform);
        if (type >= 0 && PRECISIONS.contains(tokens.get(type).text())) type = GlslLexer.nextSignificant(tokens, type);
        String shorter = type < 0 ? null : SQUARE_MATRICES.get(tokens.get(type).text());
        if (shorter == null) return false;
        tokens.set(type, new GlslLexer.Token(GlslLexer.Kind.IDENTIFIER, shorter));
        return true;
    }
}
