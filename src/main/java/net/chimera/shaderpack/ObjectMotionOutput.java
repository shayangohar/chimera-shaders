// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import com.mojang.blaze3d.vertex.VertexFormat;
import net.chimera.render.vertex.ChimeraVertexFormats;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * DLSS's motion for things that move by themselves, written by a world program as one more output: last frame's
 * clip position minus this frame's, in render pixels, with the depth CameraMotion keeps it by. Last frame's comes
 * from the vertex's move (ChimeraVertexFormats), for terrain and water a copy of the stage run at last frame's
 * time (PreviousFrameCopy), and for Flywheel's instances a second run of the instance at last frame's state.
 */
public final class ObjectMotionOutput {
    /** The fragment output, an R32G32_UINT attachment after the program's own. */
    static final String OUTPUT = "chimeraObjectMotion";
    // host fields VulkanMod fills by name (ObjectMotionUniforms), scaled so a clip's divide gives render pixels
    public static final String CLIP = "ChimeraMotionClip";
    public static final String PREVIOUS_CLIP = "ChimeraPreviousMotionClip";
    /** What the program's DynamicTransforms block gains. */
    public static final List<PackDescriptorLayout.Field> FIELDS = List.of(
            new PackDescriptorLayout.Field("mat4", CLIP), new PackDescriptorLayout.Field("mat4", PREVIOUS_CLIP));
    // terrain's; the clip motion takes this frame's raster clip to last frame's scaled clip
    public static final String CLIP_SCALE = "ChimeraMotionScale";
    public static final String PREVIOUS_CLIP_MOTION = "ChimeraPreviousClipMotion";
    public static final String PREVIOUS_TIME = "ChimeraPreviousFrameTimeCounter";
    /** What a terrain or water program's view block gains. */
    public static final List<PackDescriptorLayout.Field> TERRAIN_FIELDS = List.of(
            new PackDescriptorLayout.Field("vec4", CLIP_SCALE),
            new PackDescriptorLayout.Field("mat4", PREVIOUS_CLIP_MOTION),
            new PackDescriptorLayout.Field("float", PREVIOUS_TIME));
    /** The vec4 varyings an NVIDIA stage passes, 128 components; DLSS runs on nothing else. */
    private static final int VARYING_LOCATIONS = 32;
    /** Those Flywheel's vertex stage passes its fragment shaders (ShaderAssembly). */
    public static final int FLYWHEEL_VARYINGS = 7;
    private static final String CURRENT_VARYING = "chimeraMotionClip";
    private static final String PREVIOUS_VARYING = "chimeraPreviousMotionClip";
    private static final String MOVE_INPUT = "ChimeraMotionDelta";
    private static final String AUTHORED_MAIN = "chimeraObjectMotionMain";
    private static final String TRANSFORMS = "uniform DynamicTransforms {";
    private static final String TERRAIN_VIEW = "uniform ViewUBO {";
    /** How far, in render pixels, a pack must have moved a terrain vertex since last frame to write its motion. */
    private static final String MOVED = "0.01";
    /** How far away, in blocks, the copy still runs; past it a frame's sway is a fraction of a pixel. */
    private static final String COPIED_WITHIN = "64.0";
    /** A half float's largest value, which CameraMotion clamps off screen. */
    private static final String OFF_SCREEN = "65504.0";
    /** Interpolation and precision qualifiers, which GLSL takes before or after in and out. */
    private static final String QUALIFIERS =
            "(?:(?:flat|smooth|noperspective|centroid|sample|invariant|precise|highp|mediump|lowp)\\s+)*";
    private static final Pattern LOCATED = Pattern.compile(
            "layout\\s*\\(\\s*location\\s*=\\s*(\\d+)\\s*\\)\\s*" + QUALIFIERS + "(in|out)\\s+" + QUALIFIERS
                    + "(\\w+)\\s+\\w+\\s*(\\[[^\\]]*\\])?\\s*;");
    private static final Pattern MEMBER = Pattern.compile("(\\w+)\\s*;");
    /** A main's definition up to its parameters. */
    private static final Pattern MAIN = Pattern.compile("\\bvoid\\s+main\\s*\\(\\s*(?:void\\s*)?\\)(?=\\s*\\{)");

    private ObjectMotionOutput() {}

    /** A program's stages with the output added. */
    public record Stages(String vertex, String fragment) {}

    /** Whether a {@code stage} program drawn on {@code drawn} could write the output: a world thing with moves. */
    public static boolean applies(UniformRegistry.Stage stage, VertexFormat drawn) {
        return (stage == UniformRegistry.Stage.ENTITY || stage == UniformRegistry.Stage.BLOCK
                || stage == UniformRegistry.Stage.PARTICLE)
                && drawn.getElements().contains(ChimeraVertexFormats.MOTION_DELTA);
    }

    /** Whether a {@code stage} program draws terrain or water, whose motion a copy of its vertex stage gives. */
    public static boolean appliesToTerrain(UniformRegistry.Stage stage) {
        return stage == UniformRegistry.Stage.GEOMETRY || stage == UniformRegistry.Stage.TRANSLUCENT;
    }

    /** Why {@code plan}'s program can't write the output, or null when it can. */
    public static String refusal(PackProgramPlan plan, int attachmentLimit) {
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
     * {@link #refusal} for a terrain or water program with bound vertex stage {@code vertex}, which must also
     * animate and survive a second run (PreviousFrameCopy); a still one keeps the camera's motion, exact for it.
     */
    public static String terrainRefusal(PackProgramPlan plan, String vertex, int attachmentLimit) {
        String refusal = refusal(plan, attachmentLimit);
        if (refusal != null) return refusal;
        try {
            if (!PreviousFrameCopy.animates(vertex)) return "nothing it draws moves on its own";
            copied(vertex);
            return null;
        } catch (IllegalArgumentException uncopied) {
            return uncopied.getMessage();
        } catch (RuntimeException failure) {
            return "its vertex stage can't be copied: " + failure;
        }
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
        int varying = varyingLocation(vertex, fragment);
        String declared = vertex.substring(0, transformsEnd)
                + "    mat4 " + CLIP + ";\n    mat4 " + PREVIOUS_CLIP + ";\n" + vertex.substring(transformsEnd);
        declared = LegacyGlslConverter.insertAfterFirstLine(declared,
                "layout(location = " + move + ") in vec3 " + MOVE_INPUT + ";\n" + varyings("out", varying));
        declared = LegacyGlslConverter.injectMainPrologue(declared, PREVIOUS_VARYING + " = " + PREVIOUS_CLIP
                + " * vec4(Position + " + MOVE_INPUT + ", 1.0);");
        declared = LegacyGlslConverter.injectMainPrologue(declared,
                CURRENT_VARYING + " = " + CLIP + " * vec4(Position, 1.0);");
        return new Stages(declared, written(fragment, varying, location, false));
    }

    /**
     * The instanced stage evaluates the same vertex twice. Both positions are relative to this frame's render
     * origin, so both take this frame's camera offset. The previous clip already includes the camera's move.
     */
    static Stages addToInstances(String vertex, String fragment, List<PackDescriptorLayout.Field> hostFields,
                                 int location) {
        int varying = varyingLocation(vertex, fragment);
        boolean terrain = onTerrain(vertex);
        String block = terrain ? TERRAIN_VIEW : TRANSFORMS;
        String declared = LegacyGlslConverter.insertAfterFirstLine(withFields(vertex, block, hostFields, FIELDS),
                "#define _CHIMERA_MOTION\n" + varyings("out", varying));
        // the pack declares the clip matrices after Flywheel's main, so supply the function it calls here
        String moving = declared + "\nvoid _chimera_writeMotion() {\n"
                + "    " + CURRENT_VARYING + " = " + CLIP + " * vec4(flw_vertexPos.xyz - flw_cameraPos, 1.0);\n"
                + (terrain ? "    " + CURRENT_VARYING + ".z = 1.0;\n" : "")
                + "    " + PREVIOUS_VARYING + " = " + PREVIOUS_CLIP
                + " * vec4(_chimera_lastPosition - flw_cameraPos, 1.0);\n}\n";
        // a terrain or water program that writes its own motion has this very fragment, so both share a module
        return new Stages(moving, written(fragment, varying, location, terrain));
    }

    /**
     * A terrain or water stage that moves its own vertices: {@code position} is where one stands and {@code last}
     * where it stood last frame, both GLSL and relative to this frame's camera.
     */
    static Stages addToMoved(String vertex, String fragment, List<PackDescriptorLayout.Field> hostFields,
                             int location, String position, String last) {
        int varying = varyingLocation(vertex, fragment);
        String declared = LegacyGlslConverter.insertAfterFirstLine(
                withFields(vertex, TERRAIN_VIEW, hostFields, FIELDS), varyings("out", varying));
        declared = LegacyGlslConverter.injectMainPrologue(declared,
                PREVIOUS_VARYING + " = " + PREVIOUS_CLIP + " * vec4(" + last + ", 1.0);");
        // the program's fragment also serves vertices that keep the camera's motion, which it tells by z
        declared = LegacyGlslConverter.injectMainPrologue(declared, CURRENT_VARYING + ".z = 1.0;");
        declared = LegacyGlslConverter.injectMainPrologue(declared,
                CURRENT_VARYING + " = " + CLIP + " * vec4(" + position + ", 1.0);");
        return new Stages(declared, written(fragment, varying, location, true));
    }

    private static boolean onTerrain(String vertex) {
        return vertex.contains(TERRAIN_VIEW);
    }

    /**
     * Bound stages of a terrain or water program that also write the output at {@code location} for the vertices
     * the pack moved since last frame. {@code hostFields} are the view block's fields in the pipeline's layout.
     *
     * @throws IllegalArgumentException when the stages aren't the terrain bridge's, have no varyings to spare, or
     *     can't run twice (PreviousFrameCopy)
     */
    public static Stages addToTerrain(String vertex, String fragment, List<PackDescriptorLayout.Field> hostFields,
                                      int location) {
        int varying = varyingLocation(vertex, fragment);
        Copied copied = copied(vertex);
        String position = PreviousFrameCopy.POSITION;
        // a stage in GL's clip range converts its depth after the jitter, so after this point too
        boolean glDepth = copied.jittered() && WorldClipRange.converts(vertex);
        if (glDepth && vertex.indexOf(ClipDepth.TO_VULKAN) < vertex.indexOf(WorldJitter.SHIFT)) {
            throw new IllegalArgumentException("its depth doesn't convert after the jitter");
        }
        String motion = String.join("\n    ",
                CURRENT_VARYING + " = gl_Position * " + CLIP_SCALE + ";",
                // a vertex the pack didn't move keeps the camera's motion: its own position, last frame's camera
                "vec4 chimeraLast = gl_Position;",
                CURRENT_VARYING + ".z = 0.0;",
                "if (gl_Position.w < " + COPIED_WITHIN + ") {",
                "    " + PreviousFrameCopy.entry(copied.authored()) + "();",
                "    vec4 chimeraStill = " + position + " * " + CLIP_SCALE + ";",
                "    if (distance(chimeraStill.xy / chimeraStill.w, " + CURRENT_VARYING + ".xy / " + CURRENT_VARYING
                        + ".w) > " + MOVED + ") {",
                "        " + CURRENT_VARYING + ".z = 1.0;",
                "        chimeraLast = " + position + ";",
                "    }",
                "}",
                glDepth ? "chimeraLast.z = 0.5 * (chimeraLast.z + chimeraLast.w);" : "// in Vulkan's depth range",
                PREVIOUS_VARYING + " = " + PREVIOUS_CLIP_MOTION + " * chimeraLast;");
        String moving = copied.jittered()
                ? copied.source().replace(WorldJitter.SHIFT, motion + "\n    " + WorldJitter.SHIFT)
                : copied.source() + "\nvoid main() {\n    " + copied.authored() + "();\n    " + motion + "\n}\n";
        String declared = LegacyGlslConverter.insertAfterFirstLine(
                withFields(moving, TERRAIN_VIEW, hostFields, TERRAIN_FIELDS), varyings("out", varying));
        return new Stages(declared, written(fragment, varying, location, true));
    }

    /** A terrain vertex stage with its copy, and the authored main the copy runs as {@link PreviousFrameCopy#entry}. */
    private record Copied(String source, String authored, boolean jittered) {}

    private static Copied copied(String vertex) {
        int shifts = WorldJitter.count(vertex);
        if (shifts > 1) throw new IllegalArgumentException("the position shifts more than once");
        // the jitter's main runs the authored one, then shifts; the motion goes between
        String authored = shifts == 1 ? WorldJitter.UNJITTERED_ENTRY : AUTHORED_MAIN;
        String source = shifts == 1 ? vertex : GlslDeclarations.renameMain(vertex, AUTHORED_MAIN);
        if (source == null || !GlslTokenRewriter.containsIdentifier(source, authored)) {
            throw new IllegalArgumentException("its vertex stage has no main");
        }
        return new Copied(PreviousFrameCopy.copy(source, PREVIOUS_TIME), authored, shifts == 1);
    }

    /** The first varying location free in both stages, with two to spare. */
    private static int varyingLocation(String vertex, String fragment) {
        return freeVaryings(vertex, fragment, 2);
    }

    /**
     * The first varying location free in both stages, with {@code count} to spare.
     *
     * @throws IllegalArgumentException when they don't fit
     */
    public static int freeVaryings(String vertex, String fragment, int count) {
        int varying = Math.max(freeLocation(vertex, "out"), freeLocation(fragment, "in"));
        if (varying + count > VARYING_LOCATIONS) throw new IllegalArgumentException("no varying locations to spare");
        return varying;
    }

    static boolean sparesVaryings(String vertex, int count) {
        return freeLocation(vertex, "out") + count <= VARYING_LOCATIONS;
    }

    private static String varyings(String direction, int location) {
        return "layout(location = " + location + ") " + direction + " vec4 " + CURRENT_VARYING + ";\n"
                + "layout(location = " + (location + 1) + ") " + direction + " vec4 " + PREVIOUS_VARYING + ";\n";
    }

    /**
     * The host block declaring every field of the layout's, those the stage leaves off included, then the motion
     * fields, so each sits at the offset the host fills.
     */
    private static String withFields(String vertex, String block, List<PackDescriptorLayout.Field> hostFields,
                                     List<PackDescriptorLayout.Field> motion) {
        int view = vertex.indexOf(block);
        int viewEnd = view < 0 ? -1 : vertex.indexOf("};", view);
        if (viewEnd < 0) throw new IllegalArgumentException("missing " + block);
        List<String> declared = new ArrayList<>();
        Matcher member = MEMBER.matcher(GlslLexer.stripComments(
                vertex.substring(view + block.length(), viewEnd)));
        while (member.find()) declared.add(member.group(1));
        List<String> names = hostFields.stream().map(PackDescriptorLayout.Field::name).toList();
        if (declared.size() > names.size() || !declared.equals(names.subList(0, declared.size()))) {
            throw new IllegalArgumentException("the host block isn't the layout's");
        }
        List<PackDescriptorLayout.Field> added = new ArrayList<>(hostFields.subList(declared.size(), names.size()));
        added.addAll(motion);
        StringBuilder fields = new StringBuilder();
        added.forEach(field -> fields.append("    ").append(field.type()).append(' ').append(field.name())
                .append(";\n"));
        return vertex.substring(0, viewEnd) + fields + vertex.substring(viewEnd);
    }

    /**
     * {@code fragment} writing the output at {@code location} from the varyings at {@code varying} after its own
     * main; {@code flagged}, it writes zero where the vertex stage set the clip's z to say nothing moved.
     */
    private static String written(String fragment, int varying, int location, boolean flagged) {
        // a pattern: a Colorwheel program's stage keeps Flywheel's directives, some inside blocks, beyond GlslTree
        Matcher main = MAIN.matcher(GlslLexer.maskComments(fragment));
        if (!main.find()) throw new IllegalArgumentException("fragment stage has no main");
        String renamed = fragment.substring(0, main.start()) + "void " + AUTHORED_MAIN + "()"
                + fragment.substring(main.end());
        return LegacyGlslConverter.insertAfterFirstLine(renamed,
                varyings("in", varying) + "layout(location = " + location + ") out uvec2 " + OUTPUT + ";\n")
                + "\nvoid main() {\n"
                + "    " + AUTHORED_MAIN + "();\n"
                // a point behind last frame's camera reads off screen, so DLSS drops its history
                + "    vec2 chimeraMoved = " + PREVIOUS_VARYING + ".w > 0.0\n"
                + "            ? " + PREVIOUS_VARYING + ".xy / " + PREVIOUS_VARYING + ".w - " + CURRENT_VARYING
                + ".xy / " + CURRENT_VARYING + ".w\n"
                + "            : vec2(" + OFF_SCREEN + ");\n"
                + "    " + OUTPUT + " = uvec2(packHalf2x16(clamp(chimeraMoved, -" + OFF_SCREEN + ", " + OFF_SCREEN
                + ")), floatBitsToUint(gl_FragCoord.z));\n"
                + (flagged ? "    if (" + CURRENT_VARYING + ".z <= 0.0) " + OUTPUT + " = uvec2(0u);\n" : "")
                + "}\n";
    }

    /** The first location past every {@code direction} variable {@code source} places. */
    static int freeLocation(String source, String direction) {
        int free = 0;
        Map<String, Integer> structs = source.contains("struct") ? GlslInterfaceScanner.structSlots(source) : Map.of();
        Matcher located = LOCATED.matcher(GlslLexer.stripComments(source));
        while (located.find()) {
            if (!located.group(2).equals(direction)) continue;
            free = Math.max(free, Integer.parseInt(located.group(1))
                    + slots(located.group(3), located.group(4), structs));
        }
        return free;
    }

    /** A variable's locations: a matrix's columns, a struct's members. A miss overlaps, which glslang rejects. */
    private static int slots(String type, String array, Map<String, Integer> structs) {
        int columns = type.matches("mat[234].*") ? type.charAt(3) - '0' : structs.getOrDefault(type, 1);
        if (array == null) return columns;
        String size = array.substring(1, array.length() - 1).trim();
        if (!size.matches("\\d+")) throw new IllegalArgumentException("array size isn't a literal: " + array);
        return columns * Integer.parseInt(size);
    }
}
