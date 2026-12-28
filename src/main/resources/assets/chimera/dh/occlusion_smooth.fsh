#version 460
#include "lod_occlusion.glsl"

// Smooths what occlusion.fsh found over four by four cells, those round the corner before each.

layout(binding = 1) uniform usampler2D occlusion;

layout(location = 0) out uint result;

void main() {
    ivec2 cell = ivec2(gl_FragCoord.xy);
    uint found = texelFetch(occlusion, cell, 0).r;
    result = found;
    float depth = unpackHalf2x16(found).y;
    if (depth == 0.0) return;
    vec2 size = vec2(textureSize(occlusion, 0));
    float taken = 0.0;
    float total = 0.0;
    for (int i = 0; i < 4; i++) {
        vec4 shares;
        vec4 weights;
        readFour(textureGather(occlusion, vec2(cell + ivec2(i & 1, i >> 1) * 2 - 1) / size), depth, shares, weights);
        taken += dot(weights, shares);
        total += dot(weights, vec4(1.0));
    }
    result = packHalf2x16(vec2(taken / total, depth));
}
