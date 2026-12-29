// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import java.util.Locale;

/**
 * Writes the sprites of a batch into every mip level of their atlas: a frame as it is, or a blend of two, equal bit
 * for bit to vanilla's and VulkanMod's. Those truncate a sum of doubles, which many GPUs lack. Integers give the same
 * value but where the exact one is whole: there the doubles can fall just short and lose one, so a bit for each such
 * pair of colours says whether they do.
 */
final class SpriteShader {
    /** Texels along each side of a tile, which a work group writes. */
    static final int TILE = 8;
    /** Work groups along x, since a device may allow only 65,535 along one axis. */
    static final int ROW = 1024;
    /** A frame shown for longer isn't blended here: its rounding bits would grow with its time. */
    static final int MOST_TICKS = 1024;
    /** Words before a batch's jobs: its tiles and its jobs. */
    static final int HEADER_WORDS = 2;
    /**
     * The current and the next frame; the elapsed part of the time, zero for a plain frame, the time, and the
     * rounding bits; the place in the atlas and the size, y above x's 16 bits.
     */
    static final int JOB_WORDS = 7;
    /** A tile's job, and its number in a level below the level's {@link #LEVEL_BITS}. */
    static final int TILE_WORDS = 2;
    static final int LEVEL_BITS = 4;

    private static final String BLEND = String.format(Locale.ROOT, """
            uint blend(uint current, uint next, uint job) {
                uint elapsed = data[job + 2u];
                uint time = data[job + 3u];
                uint whole = current * (time - elapsed) + next * elapsed;
                uint value = whole / time;
                if (value * time != whole) return value;
                int steps = (int(next) - int(current)) / int(time) + int(255u / time);
                uint bit = uint(steps) * 256u + current;
                return value - ((data[data[job + 4u] + (bit >> 5u)] >> (bit & 31u)) & 1u);
            }

            uint shown(uint job, uint offset) {
                uint current = data[data[job] + offset];
                if (data[job + 2u] == 0u) return current;
                uint next = data[data[job + 1u] + offset];
                uint mixed = current & 0xFF000000u;
                for (uint shift = 0u; shift < 24u; shift += 8u) {
                    mixed |= blend((current >> shift) & 255u, (next >> shift) & 255u, job) << shift;
                }
                return mixed;
            }

            void main() {
                uint jobs = data[0];
                uint group = gl_WorkGroupID.y * %du + gl_WorkGroupID.x;
                if (group >= data[jobs]) return;
                uint tile = jobs + %du + data[jobs + 1u] * %du + group * %du;
                uint job = jobs + %du + data[tile] * %du;
                uint level = data[tile + 1u] >> %du;
                uint number = data[tile + 1u] & %du;
                uvec2 size = uvec2(data[job + 6u] & 0xFFFFu, data[job + 6u] >> 16u);
                uint offset = 0u;
                for (uint above = 0u; above < level; above++) offset += (size.x >> above) * (size.y >> above);
                size >>= level;
                uint across = (size.x + %du) / %du;
                uvec2 texel = uvec2(number %% across, number / across) * %du + gl_LocalInvocationID.xy;
                if (any(greaterThanEqual(texel, size))) return;
                vec4 colour = unpackUnorm4x8(shown(job, offset + texel.y * size.x + texel.x));
                uvec2 corner = uvec2(data[job + 5u] & 0xFFFFu, data[job + 5u] >> 16u) >> level;
                store(level, ivec2(corner + texel), colour);
            }
            """, ROW, HEADER_WORDS, JOB_WORDS, TILE_WORDS, HEADER_WORDS, JOB_WORDS, 32 - LEVEL_BITS,
            (1 << 32 - LEVEL_BITS) - 1, TILE - 1, TILE, TILE);

    private SpriteShader() {}

    /** For an atlas of so many levels, bound after the buffer. Word 0 of the buffer says where the jobs start. */
    static String source(int levels) {
        StringBuilder source = new StringBuilder(String.format(Locale.ROOT, """
                #version 450
                layout(local_size_x = %d, local_size_y = %d) in;

                layout(std430, binding = 0) readonly buffer ChimeraSprites {
                    uint data[];
                };
                """, TILE, TILE));
        StringBuilder stores = new StringBuilder();
        for (int level = 0; level < levels; level++) {
            source.append(String.format(Locale.ROOT, "layout(binding = %d, rgba8) uniform writeonly image2D level%d;%n",
                    level + 1, level));
            // an array of images would need a device feature to index
            stores.append(String.format(Locale.ROOT, "        case %du: imageStore(level%d, texel, colour); break;%n",
                    level, level));
        }
        return source.append("\nvoid store(uint level, ivec2 texel, vec4 colour) {\n    switch (level) {\n")
                .append(stores).append("    }\n}\n\n").append(BLEND).toString();
    }

    /** Words of rounding bits for a time, in lowest terms with its elapsed part. */
    static int roundingWords(int time) {
        return (2 * (255 / time) + 1) * 256 / Integer.SIZE;
    }

    /**
     * Sets the bit of each colour pair whose exact blend is whole but which the doubles round down past.
     * {@code elapsed / time} is in lowest terms, so those pairs are a multiple of {@code time} apart.
     */
    static void roundingBits(int elapsed, int time, int[] words, int at) {
        // vanilla's arithmetic; a fraction in lowest terms divides to the same double
        double weight = 1.0 - (double) elapsed / (double) time;
        double rest = 1.0 - weight;
        int reach = 255 / time;
        for (int steps = -reach; steps <= reach; steps++) {
            for (int current = 0; current < 256; current++) {
                int next = current + steps * time;
                if (next < 0 || next > 255) continue;
                int exact = current + steps * elapsed;
                if ((int) (weight * (double) current + rest * (double) next) == exact) continue;
                int bit = (steps + reach) * 256 + current;
                words[at + (bit >> 5)] |= 1 << (bit & 31);
            }
        }
    }

    /** Tiles that cover a level of this size. */
    static int tiles(int width, int height) {
        return (width + TILE - 1) / TILE * ((height + TILE - 1) / TILE);
    }
}
