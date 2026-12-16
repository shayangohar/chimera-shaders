// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

/**
 * 8-bit sRGB channels to linear light and back, as Sodium blends atlas texels. Encoding looks up the rounding
 * steps instead of taking a power, since an atlas rewrite encodes millions of channels.
 */
final class SrgbChannels {
    private static final float[] LINEAR = new float[256];
    /** STEP[k]: the least linear value that encodes above k. */
    private static final double[] STEP = new double[255];
    /** FLOOR[b]: what b / 4096 encodes to. A bucket is narrower than any gap between steps, so holds at most one. */
    private static final int[] FLOOR = new int[4096];

    static {
        for (int value = 0; value < LINEAR.length; value++) {
            float srgb = value / 255.0F;
            LINEAR[value] = srgb <= 0.04045F ? srgb / 12.92F : (float) Math.pow((srgb + 0.055F) / 1.055F, 2.4);
        }
        for (int value = 0; value < STEP.length; value++) {
            STEP[value] = decode((value + 0.5) / 255.0);
        }
        for (int bucket = 0, value = 0; bucket < FLOOR.length; bucket++) {
            while (value < STEP.length && STEP[value] <= (double) bucket / FLOOR.length) value++;
            FLOOR[bucket] = value;
        }
    }

    private SrgbChannels() {}

    static float linear(int value) {
        return LINEAR[value];
    }

    /** Clamped to 0..255. */
    static int encode(double linear) {
        int value = FLOOR[Math.clamp((long) (linear * FLOOR.length), 0, FLOOR.length - 1)];
        return value < STEP.length && STEP[value] <= linear ? value + 1 : value;
    }

    private static double decode(double srgb) {
        return srgb <= 0.04045 ? srgb / 12.92 : Math.pow((srgb + 0.055) / 1.055, 2.4);
    }
}
