// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.shaderpack.PackResourcePlan;
import net.chimera.shaderpack.PostTargetPlan;
import net.chimera.shaderpack.ProgramImageBindingManifest;
import net.chimera.shaderpack.TargetImages;
import net.chimera.shaderpack.WorldJitter;

import java.util.List;
import java.util.Set;

/**
 * The images a pack program reads, and what its name and manifest decide for every draw, worked out once.
 *
 * @param fullscreen whether it is a post or shadowcomp pass
 * @param world whether it reads colour targets as world programs do
 * @param jittered whether it draws the world DLSS upscales
 * @param materialMaps whether it samples the maps of each draw's albedo
 * @param storedTargets the targets a world program stores to as colorimgN (a hand program), ascending
 * @param depthOnly whether the build draws depth alone, and so reads neither colour targets nor the world's depth
 */
record ProgramImages(String name, ProgramImageBindingManifest manifest, Set<String> shadowSamplerSymbols,
                     boolean fullscreen, boolean world, boolean jittered, boolean materialMaps,
                     List<Integer> storedTargets, boolean depthOnly) {
    static ProgramImages of(String name, ProgramImageBindingManifest manifest, Set<String> shadowSamplerSymbols) {
        boolean world = TargetImages.world(name);
        List<Integer> stored = !world ? List.of() : manifest.entries().stream()
                .filter(entry -> entry.kind() == ProgramImageBindingManifest.Kind.TARGET_IMAGE)
                .map(entry -> PackResourcePlan.targetIndex(entry.resourceKey())).distinct().sorted().toList();
        boolean materialMaps = manifest.entries().stream()
                .anyMatch(entry -> entry.kind() == ProgramImageBindingManifest.Kind.MATERIAL_MAP);
        return new ProgramImages(name, manifest, shadowSamplerSymbols, PostTargetPlan.isFullscreenProgramName(name),
                world, WorldJitter.worldProgram(name), materialMaps, stored, false);
    }

    ProgramImages forDepthOnly() {
        return new ProgramImages(name, manifest, shadowSamplerSymbols, fullscreen, world, jittered, materialMaps,
                storedTargets, true);
    }
}
