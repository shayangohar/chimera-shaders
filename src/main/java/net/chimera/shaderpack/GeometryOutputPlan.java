// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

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
    public static final int OBJECT_MOTION_FORMAT = VK_FORMAT_R32G32_UINT;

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
        return from(PostTargetPlan.parse(programName, source, formats));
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
