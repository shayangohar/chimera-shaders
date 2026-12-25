// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import net.chimera.shaderpack.GlslLexer.Kind;
import net.chimera.shaderpack.GlslLexer.Token;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Other ways an author could have written the same shader file, each of which compiles to the same SPIR-V.
 * Directive lines, constants and comments stay as they are, since packs' options and settings are read from them.
 */
final class ShaderRewordings {
    private static final Set<String> MATRICES = Set.of("mat2", "mat3", "mat4");
    /** An option, a setting or a line the preprocessor owns. */
    private static final Pattern FIXED_LINE = Pattern.compile("^\\s*(?:#|const\\b|//).*|.*(?://|/\\*)\\s*\\[.*");
    private static final String INTERFACE = "(?:(?:flat|smooth|noperspective|centroid)\\s+)?"
            + "(?:uniform|varying|attribute|in|out)";
    private static final Pattern DECLARED_ARRAY = Pattern.compile(
            "^(\\s*(?:layout\\s*\\([^)]*\\)\\s*)?" + INTERFACE + "\\s+\\w+)\\s+(\\w+)\\s*(\\[[^]]*])(\\s*;.*)$");
    private static final Pattern DECLARED = Pattern.compile(
            "^(\\s*)(" + INTERFACE + ")\\s+(\\w+)\\s+(\\w+(?:\\s*,\\s*\\w+)*)\\s*;\\s*$");
    private static final Pattern FLOATS = Pattern.compile("float|vec[234]|mat[234]|sampler2D");
    private static final Pattern MAIN = Pattern.compile("\\bvoid(\\s+)main(\\s*)\\(\\s*\\)");
    /** A uniform whose name the pack also gives a local joins the uniform block, which moves the others. */
    static final String SHADOWING_NAMES = "shadowing-names";
    /** Functions and structs of authors often reuse the names of uniforms and varyings. */
    private static final String SHADOWING = """
            struct RewordedInputs { float frameTimeCounter; vec3 cameraPosition; vec4 entityColor; vec2 texcoord; };
            float rewordedShadowing(vec2 texcoord, float frameTimeCounter, vec4 entityColor, vec3 cameraPosition) {
                RewordedInputs inputs = RewordedInputs(frameTimeCounter, cameraPosition, entityColor, texcoord);
                float viewWidth = inputs.texcoord.x + inputs.entityColor.a;
                { vec3 sunPosition = inputs.cameraPosition; viewWidth += sunPosition.x; }
                return viewWidth * inputs.frameTimeCounter;
            }
            """;

    private ShaderRewordings() {}

    /** Every rewording of a file's text, by name. */
    static Map<String, UnaryOperator<String>> all() {
        Map<String, UnaryOperator<String>> all = new LinkedHashMap<>();
        all.put("matrix-names", text -> tokens(text, ShaderRewordings::matrixName));
        all.put("spaces", text -> tokens(text, (token, before, after) -> around(token, before, after, " ")));
        all.put("comments", text -> tokens(text, (token, before, after) ->
                token.kind() == Kind.SYMBOL && ",;{".contains(token.text()) ? token.text() + " /* reworded; */"
                        : token.text()));
        all.put("line-breaks", text -> tokens(text, (token, before, after) -> around(token, before, after, "\n")));
        all.put("short-numbers", text -> tokens(text, ShaderRewordings::shortNumber));
        all.put("parentheses", text -> tokens(text, ShaderRewordings::parenthesised));
        all.put("main-void", text -> MAIN.matcher(text).replaceAll("void$1main$2(void)"));
        all.put("array-on-type", text -> lines(text, line -> DECLARED_ARRAY.matcher(line).replaceFirst("$1$3 $2$4")));
        all.put("split-declarations", text -> lines(text, ShaderRewordings::split));
        all.put("joined-declarations", ShaderRewordings::joined);
        all.put("precision", text -> lines(text, ShaderRewordings::precise));
        all.put(SHADOWING_NAMES, text -> beforeMain(text, SHADOWING));
        all.put("windows-lines", text -> text.replace("\r\n", "\n").replace("\n", "\r\n"));
        all.put("no-last-line-end", String::stripTrailing);
        return all;
    }

    /** The rewordings in groups that do not undo each other; a pack that passes a group passes each of it alone. */
    static Map<String, UnaryOperator<String>> grouped() {
        Set<String> second = Set.of("split-declarations", "comments", "line-breaks", "no-last-line-end");
        Map<String, UnaryOperator<String>> grouped = new LinkedHashMap<>();
        all().forEach((name, rewording) -> grouped.merge(name.equals(SHADOWING_NAMES) ? name
                        : second.contains(name) ? "group-2" : "group-1", rewording,
                (first, next) -> text -> next.apply(first.apply(text))));
        return grouped;
    }

    @FunctionalInterface
    private interface TokenRewording {
        /** The new text of {@code token}; the neighbours are the next significant ones, null at a line's ends. */
        String apply(Token token, Token before, Token after);
    }

    /** Rewrites the code tokens of every line that is no option, directive or comment. */
    private static String tokens(String text, TokenRewording rewording) {
        return lines(text, line -> {
            List<Token> tokens = GlslLexer.lex(line);
            StringBuilder result = new StringBuilder();
            for (int index = 0; index < tokens.size(); index++) {
                Token token = tokens.get(index);
                result.append(token.significant()
                        ? rewording.apply(token, neighbour(tokens, index, -1), neighbour(tokens, index, 1))
                        : token.text());
            }
            return result.toString();
        });
    }

    private static Token neighbour(List<Token> tokens, int index, int step) {
        for (int at = index + step; at >= 0 && at < tokens.size(); at += step) {
            if (tokens.get(at).significant()) return tokens.get(at);
        }
        return null;
    }

    /** Applies {@code rewording} to each line outside comments, directives, options and constants. */
    private static String lines(String text, UnaryOperator<String> rewording) {
        String normal = text.replace("\r\n", "\n");
        List<String> result = new ArrayList<>();
        boolean comment = false;
        boolean fixed = false;
        for (String line : normal.split("\n", -1)) {
            boolean starts = comment;
            comment = endsInComment(line, comment);
            boolean keep = fixed || starts || comment || FIXED_LINE.matcher(line).matches();
            // a directive or constant may run over several lines
            fixed = keep && !starts && (line.endsWith("\\")
                    || (fixed || line.strip().startsWith("const")) && !line.contains(";"));
            result.add(keep ? line : rewording.apply(line));
        }
        return String.join("\n", result);
    }

    private static boolean endsInComment(String line, boolean starts) {
        boolean inside = starts;
        for (int index = 0; index < line.length(); index++) {
            if (inside) {
                int end = line.indexOf("*/", index);
                if (end < 0) return true;
                index = end + 1;
                inside = false;
            } else if (line.startsWith("//", index)) {
                return false;
            } else if (line.startsWith("/*", index)) {
                index++;
                inside = true;
            }
        }
        return inside;
    }

    private static String matrixName(Token token, Token before, Token after) {
        boolean type = token.kind() == Kind.IDENTIFIER && MATRICES.contains(token.text());
        return type ? token.text() + "x" + token.text().charAt(3) : token.text();
    }

    /** {@code separator} on both sides of brackets, commas, semicolons and dots, which never join another symbol. */
    private static String around(Token token, Token before, Token after, String separator) {
        boolean apart = token.kind() == Kind.SYMBOL && "()[]{},;.".contains(token.text());
        return apart ? separator + token.text() + separator : token.text();
    }

    /** {@code 1.} for {@code 1.0} and {@code .5} for {@code 0.5}. */
    private static String shortNumber(Token token, Token before, Token after) {
        if (token.kind() != Kind.NUMBER) return token.text();
        String number = token.text();
        if (number.matches("[1-9]\\d*\\.0")) return number.substring(0, number.length() - 1);
        return number.matches("0\\.\\d*[1-9]") ? number.substring(1) : number;
    }

    /** A name or number that is one whole operand of a product; not a macro's, whose value may be a sum. */
    private static String parenthesised(Token token, Token before, Token after) {
        boolean operand = token.kind() == Kind.NUMBER
                || token.kind() == Kind.IDENTIFIER && !token.text().equals(token.text().toUpperCase(Locale.ROOT));
        boolean starts = before != null && Set.of("=", "*", "+", "-", ",", "return").contains(before.text());
        boolean ends = after != null && Set.of("*", "+", ";").contains(after.text());
        boolean declared = before != null && before.text().equals(",") && after != null && after.text().equals(";");
        return operand && starts && ends && !declared ? "(" + token.text() + ")" : token.text();
    }

    private static String precise(String line) {
        Matcher declared = DECLARED.matcher(line);
        if (!declared.matches() || !FLOATS.matcher(declared.group(3)).matches()) return line;
        return declared.group(1) + declared.group(2) + " highp " + declared.group(3) + " " + declared.group(4) + ";";
    }

    private static String split(String line) {
        Matcher declared = DECLARED.matcher(line);
        if (!declared.matches() || !declared.group(4).contains(",")) return line;
        String start = declared.group(1) + declared.group(2) + " " + declared.group(3) + " ";
        return Pattern.compile("\\s*,\\s*").splitAsStream(declared.group(4))
                .map(name -> start + name + ";").collect(Collectors.joining("\n"));
    }

    /** Runs of lines that declare one type each become one declaration. */
    private static String joined(String text) {
        List<String> result = new ArrayList<>();
        String open = null;
        for (String line : lines(text, UnaryOperator.identity()).split("\n", -1)) {
            Matcher declared = DECLARED.matcher(line);
            String start = declared.matches() ? declared.group(1) + declared.group(2) + " " + declared.group(3) : null;
            if (start != null && start.equals(open)) {
                String last = result.removeLast();
                result.add(last.substring(0, last.lastIndexOf(';')) + ", " + declared.group(4) + ";");
            } else {
                result.add(line);
            }
            open = start;
        }
        return String.join("\n", result);
    }

    private static String beforeMain(String text, String declarations) {
        Matcher main = Pattern.compile("(?m)^[ \\t]*void\\s+main\\s*\\(").matcher(text);
        if (!main.find()) return text;
        return text.substring(0, main.start()) + declarations + text.substring(main.start());
    }
}
