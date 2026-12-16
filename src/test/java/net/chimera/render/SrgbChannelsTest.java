// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Encoding through the rounding steps equals rounding the sRGB curve, and decoding inverts it. */
final class SrgbChannelsTest {
    @Test
    void encodingMatchesTheRoundedCurve() {
        for (int sample = 0; sample <= 400_000; sample++) {
            double linear = sample / 400_000.0;
            assertEquals(curve(linear), SrgbChannels.encode(linear), "linear " + linear);
        }
    }

    /** Each rounding step lands on its own side, however the lookup's buckets fall around it. */
    @Test
    void encodingStepsExactlyAtTheRoundingPoints() {
        for (int value = 0; value < 255; value++) {
            double srgb = (value + 0.5) / 255.0;
            double step = srgb <= 0.04045 ? srgb / 12.92 : Math.pow((srgb + 0.055) / 1.055, 2.4);
            assertEquals(value + 1, SrgbChannels.encode(step));
            assertEquals(value, SrgbChannels.encode(Math.nextDown(step)));
        }
    }

    @Test
    void everyChannelValueSurvivesARoundTrip() {
        for (int value = 0; value < 256; value++) {
            assertEquals(value, SrgbChannels.encode(SrgbChannels.linear(value)));
        }
    }

    @Test
    void encodingClampsOutsideTheUnitRange() {
        assertEquals(0, SrgbChannels.encode(-0.5));
        assertEquals(255, SrgbChannels.encode(1.5));
    }

    private static int curve(double linear) {
        double encoded = linear <= 0.0031308 ? linear * 12.92 : 1.055 * Math.pow(linear, 1 / 2.4) - 0.055;
        return (int) Math.round(Math.min(1, Math.max(0, encoded)) * 255);
    }
}
