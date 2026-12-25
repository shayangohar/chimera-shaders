// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.upscale;

import net.chimera.config.Upscaling;

/** The pack's render size for {@code method} at {@code quality}. */
public record Upscale(Upscaling method, UpscaleQuality quality, int width, int height) {}
