// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import com.mojang.blaze3d.vertex.VertexFormat;
import net.chimera.render.vertex.ChimeraVertexFormats;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * DLSS's motion for things that move by themselves, written by a world entity, block-entity or particle program as
 * one more output. Its vertex stage passes this frame's and last frame's clip positions, the latter from the
 * vertex's move (ChimeraVertexFormats) and the camera's; its fragment stage writes their difference in render pixels
 * with its depth, the tag CameraMotion keeps it by.
 */
public final class ObjectMotionOutput {
    /** The fragment output, an R32G32_UINT attachment after the program's own. */
    static final String OUTPUT = "chimeraObjectMotion";
    // host fields VulkanMod fills by name: this frame's player space to clip, and to last frame's clip, each scaled
    // so its divide gives render pixels
    public static final String CLIP = "ChimeraMotionClip";
    public static final String PREVIOUS_CLIP = "ChimeraPreviousMotionClip";
    /** What the program's DynamicTransforms block gains. */
    public static final List<PackDescriptorLayout.Field> FIELDS = List.of(
            new PackDescriptorLayout.Field("mat4", CLIP), new PackDescriptorLayout.Field("mat4", PREVIOUS_CLIP));
    /** The vec4 varyings an NVIDIA stage passes, 128 components; DLSS runs on nothing else. */
    private static final int VARYING_LOCATIONS = 32;
    private static final String CURRENT_VARYING = "chimeraMotionClip";
    private static final String PREVIOUS_VARYING = "chimeraPreviousMotionClip";
    private static final String MOVE_INPUT = "ChimeraMotionDelta";
    private static final String AUTHORED_MAIN = "chimeraObjectMotionMain";
    private static final String TRANSFORMS = "uniform DynamicTransforms {";
    /** A half float's largest value, which CameraMotion clamps off screen. */
    private static final String OFF_SCREEN = "65504.0";
    /** Interpolation and precision qualifiers, which GLSL takes before or after in and out. */
    private static final String QUALIFIERS =
            "(?:(?:flat|smooth|noperspective|centroid|sample|invariant|precise|highp|mediump|lowp)\\s+)*";
    private static final Pattern LOCATED = Pattern.compile(
            "layout\\s*\\(\\s*location\\s*=\\s*(\\d+)\\s*\\)\\s*" + QUALIFIERS + "(in|out)\\s+" + QUALIFIERS
                    + "(\\w+)\\s+\\w+\\s*(\\[[^\\]]*\\])?\\s*;");

    private ObjectMotionOutput() {}

    /** A program's stages with the output added. */
    public record Stages(String vertex, String fragment) {}

    /** Whether a {@code stage} program drawn on {@code drawn} could write the output: a world thing with moves. */
    public static boolean applies(UniformRegistry.Stage stage, VertexFormat drawn) {
        return (stage == UniformRegistry.Stage.ENTITY || stage == UniformRegistry.Stage.BLOCK
                || stage == UniformRegistry.Stage.PARTICLE)
                && drawn.getElements().contains(ChimeraVertexFormats.MOTION_DELTA);
    }

    /**
     * Why {@code plan}'s program can't write the output, or null when it can: it draws things with moves of their
     * own, runs vertex and fragment stages only, has an attachment free under {@code attachmentLimit}, and leaves
     * the depth to the rasterizer. The crumbling overlay has no owner, and a beacon beam's scrolling UV never matches.
     */
    public static String refusal(PackProgramPlan plan, int attachmentLimit) {
        if (plan.name().equals("gbuffers_damagedblock") || plan.name().equals("gbuffers_beaconbeam")) {
            return "nothing it draws moves on its own";
        }
        if (!plan.betweenStages().present().isEmpty()) return "it runs stages between vertex and fragment";
        GeometryOutputPlan outputs = plan.geometryOutputPlan();
        if (outputs == null || !outputs.executable()) return "it has no output plan";
        if (outputs.targetSlots().size() >= attachmentLimit) return "it takes every attachment";
        if (GlslTokenRewriter.containsIdentifier(plan.convertedFragment(), "gl_FragDepth")) {
            return "it writes its own depth";
        }
        return null;
    }

    /**
     * Bound stages of a program drawn on {@code drawn} that also write the output at {@code location}.
     *
     * @throws IllegalArgumentException when the stages aren't the entity bridge's, or have no varyings to spare
     */
    public static Stages add(String vertex, String fragment, VertexFormat drawn, int location) {
        int move = drawn.getElements().indexOf(ChimeraVertexFormats.MOTION_DELTA);
        int transforms = vertex.indexOf(TRANSFORMS);
        int transformsEnd = transforms < 0 ? -1 : vertex.indexOf("};", transforms);
        if (move < 0 || transformsEnd < 0 || !GlslTokenRewriter.containsIdentifier(vertex, "Position")) {
            throw new IllegalArgumentException("not an entity bridge vertex stage");
        }
        int varying = Math.max(freeLocation(vertex, "out"), freeLocation(fragment, "in"));
        if (varying + 2 > VARYING_LOCATIONS) throw new IllegalArgumentException("no varying locations to spare");
        String declared = vertex.substring(0, transformsEnd)
                + "    mat4 " + CLIP + ";\n    mat4 " + PREVIOUS_CLIP + ";\n" + vertex.substring(transformsEnd);
        declared = LegacyGlslConverter.insertAfterFirstLine(declared,
                "layout(location = " + move + ") in vec3 " + MOVE_INPUT + ";\n"
                        + "layout(location = " + varying + ") out vec4 " + CURRENT_VARYING + ";\n"
                        + "layout(location = " + (varying + 1) + ") out vec4 " + PREVIOUS_VARYING + ";\n");
        declared = LegacyGlslConverter.injectMainPrologue(declared, PREVIOUS_VARYING + " = " + PREVIOUS_CLIP
                + " * vec4(Position + " + MOVE_INPUT + ", 1.0);");
        declared = LegacyGlslConverter.injectMainPrologue(declared,
                CURRENT_VARYING + " = " + CLIP + " * vec4(Position, 1.0);");

        String renamed = GlslDeclarations.renameMain(fragment, AUTHORED_MAIN);
        if (renamed == null) throw new IllegalArgumentException("fragment stage has no main");
        String written = LegacyGlslConverter.insertAfterFirstLine(renamed,
                "layout(location = " + varying + ") in vec4 " + CURRENT_VARYING + ";\n"
                        + "layout(location = " + (varying + 1) + ") in vec4 " + PREVIOUS_VARYING + ";\n"
                        + "layout(location = " + location + ") out uvec2 " + OUTPUT + ";\n")
                + "\nvoid main() {\n"
                + "    " + AUTHORED_MAIN + "();\n"
                // a point behind last frame's camera reads off screen, so DLSS drops its history
                + "    vec2 chimeraMoved = " + PREVIOUS_VARYING + ".w > 0.0\n"
                + "            ? " + PREVIOUS_VARYING + ".xy / " + PREVIOUS_VARYING + ".w - " + CURRENT_VARYING
                + ".xy / " + CURRENT_VARYING + ".w\n"
                + "            : vec2(" + OFF_SCREEN + ");\n"
                + "    " + OUTPUT + " = uvec2(packHalf2x16(clamp(chimeraMoved, -" + OFF_SCREEN + ", " + OFF_SCREEN
                + ")), floatBitsToUint(gl_FragCoord.z));\n"
                + "}\n";
        return new Stages(declared, written);
    }

    /** The first location past every {@code direction} variable {@code source} places. */
    static int freeLocation(String source, String direction) {
        int free = 0;
        Matcher located = LOCATED.matcher(GlslLexer.stripComments(source));
        while (located.find()) {
            if (!located.group(2).equals(direction)) continue;
            free = Math.max(free, Integer.parseInt(located.group(1)) + slots(located.group(3), located.group(4)));
        }
        return free;
    }

    /** The locations a variable takes: one per matrix column. A miss overlaps, which glslang rejects. */
    private static int slots(String type, String array) {
        int columns = type.matches("mat[234].*") ? type.charAt(3) - '0' : 1;
        if (array == null) return columns;
        String size = array.substring(1, array.length() - 1).trim();
        if (!size.matches("\\d+")) throw new IllegalArgumentException("array size isn't a literal: " + array);
        return columns * Integer.parseInt(size);
    }
}
