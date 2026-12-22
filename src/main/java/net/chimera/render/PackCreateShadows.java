// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.render.shader.InstancedPasses;

/**
 * What a loaded pack itself does with the shadows of Create's parts: which cast, how far away in blocks, and how far
 * the pack's shadows reach at all.
 */
public record PackCreateShadows(InstancedPasses.Casters casters, int distance, int reach) {}
