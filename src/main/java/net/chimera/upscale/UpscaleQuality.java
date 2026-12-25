// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.upscale;

/** How far below the window's size an upscaler has the world drawn; DLAA, AMD's Native AA, draws it at that size. */
public enum UpscaleQuality {
    QUALITY, BALANCED, PERFORMANCE, ULTRA_PERFORMANCE, DLAA
}
