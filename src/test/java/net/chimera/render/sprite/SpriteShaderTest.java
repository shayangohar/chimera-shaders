// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class SpriteShaderTest {
    @Test
    void integersAndRoundingBitsGiveWhatTheDoublesGive() {
        int rounded = 0;
        for (int time : new int[] {2, 3, 5, 7, 8, 10, 12, 20, 24, 49, 60, 100, 255, 256, 300, 1024}) {
            for (int elapsed = 1; elapsed < time; elapsed += time > 60 ? 7 : 1) {
                int divisor = gcd(elapsed, time);
                int part = elapsed / divisor;
                int whole = time / divisor;
                int[] bits = new int[SpriteShader.roundingWords(whole)];
                SpriteShader.roundingBits(part, whole, bits, 0);
                for (int word : bits) rounded += Integer.bitCount(word);
                for (int pair = 0; pair < 65536; pair++) {
                    int current = pair >> 8;
                    int next = pair & 255;
                    // SpriteContents.InterpolationData.mix
                    double delta = 1.0 - (double) elapsed / (double) time;
                    int expected = (int) (delta * (double) current + (1.0 - delta) * (double) next);
                    if (expected != blend(current, next, part, whole, bits, 0)) {
                        assertEquals(expected, blend(current, next, part, whole, bits, 0),
                                current + " to " + next + " at " + elapsed + "/" + time);
                    }
                }
            }
        }
        assertTrue(rounded > 0, "some whole blends round down");
    }

    /** The shader's {@code blend}. */
    static int blend(int current, int next, int elapsed, int time, int[] words, int rounding) {
        int whole = current * (time - elapsed) + next * elapsed;
        int value = whole / time;
        if (value * time != whole) return value;
        int bit = ((next - current) / time + 255 / time) * 256 + current;
        return value - (words[rounding + (bit >> 5)] >>> (bit & 31) & 1);
    }

    private static int gcd(int a, int b) {
        return b == 0 ? a : gcd(b, a % b);
    }
}
