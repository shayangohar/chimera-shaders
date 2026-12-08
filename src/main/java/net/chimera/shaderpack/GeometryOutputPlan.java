// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32_UINT;

/**
 * The colour outputs of a geometry family's program, from its DRAWBUFFERS or RENDERTARGETS directives.
 * {@code snapshotTargets} are outputs the program also samples; Vulkan cannot sample an attachment inside its
 * render pass, so the program reads a copy taken as its window opens. {@code objectMotion} adds DLSS's object
 * motion target after them (ObjectMotionOutput).
 */
public record GeometryOutputPlan(
        String programName,
        PostTargetPlan targetPlan,
        List<String> deviations,
        boolean executable,
        List<Integer> snapshotTargets,
        boolean objectMotion
) {
    /** The object motion target's format. */
    public static final int OBJECT_MOTION_FORMAT = VK_FORMAT_R32G32_UINT;
    private static final Pattern TARGET_COMMENT = Pattern.compile(
            "(?is)/\\*\\s*(DRAWBUFFERS|RENDERTARGETS)\\s*:\\s*([^*]*?)\\*/");

    public GeometryOutputPlan {
        programName = programName == null ? "" : programName;
        deviations = deviations == null ? List.of() : deviations.stream().distinct().sorted().toList();
        snapshotTargets = snapshotTargets == null ? List.of() : List.copyOf(snapshotTargets);
    }

    public static GeometryOutputPlan empty(String programName) {
        PostTargetPlan plan = PostTargetPlan.parse(programName, "", Map.of()).plan();
        return new GeometryOutputPlan(programName, plan, List.of(), true, List.of(), false);
    }

    /** This plan, with the outputs the program also samples. */
    public GeometryOutputPlan withSnapshotTargets(List<Integer> targets) {
        return new GeometryOutputPlan(programName, targetPlan, deviations, executable, targets, objectMotion);
    }

    /** This plan, with the object motion target after the program's own. */
    public GeometryOutputPlan withObjectMotion() {
        return new GeometryOutputPlan(programName, targetPlan, deviations, executable, snapshotTargets, true);
    }

    /** The object motion output's location and attachment: the one after the program's own. */
    public int objectMotionLocation() {
        return targetSlots().size();
    }

    public static GeometryOutputPlan parse(
            String programName,
            String source,
            Map<Integer, Integer> formats
    ) {
        String text = source == null ? "" : source;
        List<List<Integer>> routes = routes(text);
        if (routes.size() > 1 && routes.stream().allMatch(route -> route != null && !route.isEmpty())) {
            // Iris takes the last route (CommentDirectiveParser); the source is already branch-resolved
            List<Integer> selected = routes.get(routes.size() - 1);
            String canonical = selected.stream().map(String::valueOf)
                    .reduce((left, right) -> left + "," + right).orElse("0");
            text = TARGET_COMMENT.matcher(text).replaceAll("");
            text = "/* RENDERTARGETS: " + canonical + " */\n" + text;
        }
        return from(PostTargetPlan.parse(programName, text, formats));
    }

    private static GeometryOutputPlan from(PostTargetPlan.ParseResult parsed) {
        List<String> deviations = parsed.deviations().stream()
                .map(value -> value.startsWith("FINAL_")
                        ? value : value.replaceFirst("^POST_", "GEOMETRY_"))
                .distinct().sorted().toList();
        boolean executable = parsed.plan().executable()
                && deviations.stream().noneMatch(value -> value.startsWith("GEOMETRY_"));
        return new GeometryOutputPlan(parsed.plan().programName(), parsed.plan(), deviations, executable, List.of(),
                false);
    }

    private static List<List<Integer>> routes(String source) {
        List<List<Integer>> result = new ArrayList<>();
        Matcher comment = TARGET_COMMENT.matcher(source);
        while (comment.find()) {
            List<String> deviations = new ArrayList<>();
            List<Integer> route = PostTargetPlan.parseCommentTargets(comment.group(1), comment.group(2), deviations);
            result.add(deviations.isEmpty() ? route : List.of());
        }
        return result;
    }

    public List<Integer> targetSlots() {
        return targetPlan == null ? List.of(0) : targetPlan.targetSlots();
    }

    public List<Integer> outputLocations() {
        return targetPlan == null ? List.of() : targetPlan.outputLocations();
    }

    /** Each attachment's format, the object motion target's last. */
    public int[] outputFormatsArray() {
        int[] formats = targetPlan == null ? new int[] {PostTargetPlan.DEFAULT_FORMAT}
                : targetPlan.outputFormatsArray();
        if (!objectMotion) return formats;
        int[] withMotion = Arrays.copyOf(formats, formats.length + 1);
        withMotion[formats.length] = OBJECT_MOTION_FORMAT;
        return withMotion;
    }

    public boolean requiresMrt() {
        return targetSlots().size() > 1;
    }

    /** Whether an executable plan writes more than target 0, which the host attachment alone serves. */
    public boolean requiresDynamicAttachments() {
        return executable && (objectMotion || !targetSlots().equals(List.of(0)));
    }

    public int targetForOutput(int location) {
        return targetPlan.targetForOutput(location);
    }
}
