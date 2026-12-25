// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.upscale;

/** The pack's render size at {@code quality}. */
public record Upscale(UpscaleQuality quality, int width, int height) {}
