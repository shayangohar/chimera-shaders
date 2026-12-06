// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

/** DLSS's sub-pixel jitter: Halton (2, 3) in render pixels, cycling through NVIDIA's phase count for the scale. */
public final class DlssJitter {
    private DlssJitter() {}

    /** NVIDIA's guide: 8 x (display / render)^2 phases, from the width ratio, so DLAA's 8 at least. */
    public static int phases(int displayWidth, int renderWidth) {
        double ratio = displayWidth / (double) renderWidth;
        return Math.max(8, (int) Math.round(8 * ratio * ratio));
    }

    /** Frame {@code index}'s offset, x then y, each from -0.5 to 0.5 render pixels. */
    public static float[] offset(long index, int phases) {
        int phase = (int) Math.floorMod(index, (long) phases) + 1;
        return new float[] {(float) (halton(phase, 2) - 0.5), (float) (halton(phase, 3) - 0.5)};
    }

    /**
     * An offset as the world's clip-space shift: two clip units span the render size, and the world's GL rows
     * run up, so DLSS reads the same offset as the content's shift in stored rows.
     */
    public static float[] clipUnits(float[] offset, int renderWidth, int renderHeight) {
        return new float[] {2 * offset[0] / renderWidth, 2 * offset[1] / renderHeight};
    }

    /** Halton's sequence in {@code base}; index 0 is 0. */
    static double halton(int index, int base) {
        double scale = 1;
        double result = 0;
        for (int rest = index; rest > 0; rest /= base) {
            scale /= base;
            result += scale * (rest % base);
        }
        return result;
    }
}
