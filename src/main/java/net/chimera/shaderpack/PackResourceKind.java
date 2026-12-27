// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

/** What a pack program's sampler reads. */
public enum PackResourceKind {
    TARGET,
    DEPTH,
    SHADOW_DEPTH,
    SHADOW_COLOR,
    NOISE,
    PACK_TEXTURE,
    /** A raw texture file declared with its type, format and size; it replaces only a sampler of the same type. */
    RAW_TEXTURE,
    ADVANCED_IMAGE,
    /** A resource pack's normal or specular map, found at draw time from the bound albedo. */
    MATERIAL_MAP,
    /** The 1x1 smoothed centre depth fullscreen passes read as iris_centerDepthSmooth. */
    CENTER_DEPTH,
    /** Distant Horizons' own depth, dhDepthTex or dhDepthTex1, while it draws. */
    LOD_DEPTH,
    UNSERVED
}
