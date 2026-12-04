// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The draw buffers a post pass overwrites in full: unblended, every channel of every pixel of the quad. */
public final class PostPassCover {
    private static final Set<String> FULL_OUTPUT_TYPES = Set.of("vec4", "ivec4", "uvec4");
    // each lets a fragment keep what the attachment held
    private static final List<String> PARTIAL_FRAGMENT =
            List.of("discard", "demote", "terminateInvocation", "gl_SampleMask");
    private static final List<String> CLIPPING_VERTEX = List.of("gl_ClipDistance", "gl_CullDistance");

    private PostPassCover() {}

    /** A bit per target {@code program} overwrites in full where it writes it. */
    public static int targets(PackProgramPlan program) {
        if (!wholePass(program)) return 0;
        PostTargetPlan plan = program.targetPlan();
        Map<Integer, String> outputs = new HashMap<>();
        for (PostTargetPlan.ModernOutput output : PostTargetPlan.modernOutputs(program.convertedFragment())) {
            outputs.put(output.location(), output.name());
        }
        Set<String> partial = channelWrites(program.convertedFragment());
        List<Integer> slots = plan.targetSlots();
        PackBlendPlan.Mode[] blends = program.blendPlan().attachments(slots);
        int covered = 0;
        for (int location = 0; location < slots.size(); location++) {
            String output = outputs.get(location);
            if (writesWhole(plan, location) && output != null && !partial.contains(output)
                    && unblended(blends, location)) {
                covered |= 1 << slots.get(location);
            }
        }
        return covered;
    }

    /** Whether {@code program} is a post pass that draws every fragment of the whole quad. */
    private static boolean wholePass(PackProgramPlan program) {
        PostTargetPlan plan = program == null ? null : program.targetPlan();
        if (plan == null || plan.isFinal() || plan.writesNoOutput()) return false;
        // a geometry or tessellation stage decides what is drawn
        BetweenStages between = program.betweenStages();
        return (between == null || between.present().isEmpty())
                && wholeFragments(program.convertedFragment()) && fullscreen(program.convertedVertex());
    }

    /** A post pass draws unblended unless its blend directive says otherwise. */
    private static boolean unblended(PackBlendPlan.Mode[] blends, int location) {
        PackBlendPlan.Mode blend = blends == null ? null : blends[location];
        return blend == null || !blend.enabled();
    }

    /** Whether a fragment stage keeps every fragment and sample. */
    static boolean wholeFragments(String fragment) {
        return fragment != null
                && PARTIAL_FRAGMENT.stream().noneMatch(name -> GlslTokenRewriter.containsIdentifier(fragment, name));
    }

    /** Variables reached into by channel or index, as {@code out.rgb}; a driver may store only those channels. */
    private static Set<String> channelWrites(String fragment) {
        List<GlslLexer.Token> tokens = significant(fragment);
        Set<String> names = new HashSet<>();
        for (int index = 0; index + 1 < tokens.size(); index++) {
            GlslLexer.Token next = tokens.get(index + 1);
            if (tokens.get(index).kind() == GlslLexer.Kind.IDENTIFIER && (next.symbol(".") || next.symbol("["))) {
                names.add(tokens.get(index).text());
            }
        }
        return names;
    }

    /** Whether output {@code location} writes a whole vector into a target no other output shares. */
    private static boolean writesWhole(PostTargetPlan plan, int location) {
        List<Integer> slots = plan.targetSlots();
        int target = slots.get(location);
        return target >= 0 && target <= PostTargetPlan.MAX_TARGET && Collections.frequency(slots, target) == 1
                && plan.outputLocations().contains(location)
                && FULL_OUTPUT_TYPES.contains(plan.outputType(location)) && plan.outputComponent(location) == 0;
    }

    /**
     * Whether a post vertex stage draws the whole quad: Chimera's own, or one whose main sets gl_Position only to
     * chimeraFullscreenPosition(), at its top level, before any return.
     */
    static boolean fullscreen(String vertex) {
        if (vertex == null) return true;
        if (!vertex.endsWith(PostVertexBridge.MAIN_SUFFIX)) return false;
        String own = vertex.substring(0, vertex.length() - PostVertexBridge.MAIN_SUFFIX.length());
        if (CLIPPING_VERTEX.stream().anyMatch(name -> GlslTokenRewriter.containsIdentifier(own, name))) return false;
        List<GlslLexer.Token> tokens = significant(own);
        Scopes scopes = Scopes.of(tokens);
        boolean assigned = false;
        for (int index = 0; index < tokens.size(); index++) {
            GlslLexer.Token token = tokens.get(index);
            boolean main = "chimeraPostMain".equals(scopes.functions()[index]);
            // a return before the position leaves part of the quad undrawn
            if (token.identifier("return") && main && !assigned) return false;
            if (!token.identifier("gl_Position")) continue;
            if (!main || scopes.depths()[index] != 1 || !fullscreenAssignment(tokens, index)) return false;
            assigned = true;
        }
        return assigned;
    }

    private static List<GlslLexer.Token> significant(String source) {
        return GlslLexer.lex(source).stream().filter(GlslLexer.Token::significant).toList();
    }

    /** For each token, the function whose body holds it, else null, and its brace depth. */
    private record Scopes(String[] functions, int[] depths) {
        static Scopes of(List<GlslLexer.Token> tokens) {
            Scopes scopes = new Scopes(new String[tokens.size()], new int[tokens.size()]);
            int depth = 0;
            String function = null;
            String declared = null;
            for (int index = 0; index < tokens.size(); index++) {
                GlslLexer.Token token = tokens.get(index);
                if (token.symbol("{")) {
                    if (depth++ == 0) function = declared;
                } else if (token.symbol("}")) {
                    depth = Math.max(0, depth - 1);
                } else if (depth == 0 && token.kind() == GlslLexer.Kind.IDENTIFIER && index + 1 < tokens.size()
                        && tokens.get(index + 1).symbol("(")) {
                    declared = token.text();
                }
                scopes.functions()[index] = depth > 0 ? function : null;
                scopes.depths()[index] = depth;
            }
            return scopes;
        }
    }

    /** {@code gl_Position = chimeraFullscreenPosition();} as a statement of its own, starting at {@code at}. */
    private static boolean fullscreenAssignment(List<GlslLexer.Token> tokens, int at) {
        if (at + 5 >= tokens.size() || at == 0) return false;
        GlslLexer.Token before = tokens.get(at - 1);
        return (before.symbol(";") || before.symbol("{") || before.symbol("}"))
                && tokens.get(at + 1).symbol("=")
                && tokens.get(at + 2).identifier("chimeraFullscreenPosition")
                && tokens.get(at + 3).symbol("(")
                && tokens.get(at + 4).symbol(")")
                && tokens.get(at + 5).symbol(";");
    }
}
