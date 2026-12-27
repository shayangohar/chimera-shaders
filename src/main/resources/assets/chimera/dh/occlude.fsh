#version 460
#include "lod_frame.glsl"

// Takes from each LOD pixel what occlusion.fsh found round it, whose image is half as wide and high.

const float GONE = 1600.0; // as there

layout(binding = 1) uniform sampler2D depths;
layout(binding = 2) uniform usampler2D occlusion;

layout(location = 0) out vec4 result; // alpha is what is left of the colour

// a bell over the four of a row or column that lie nearest, which are centred on every other pixel
vec4 bell(int texel) {
    return (texel & 1) == 0 ? vec4(0.2466, 0.7047, 1.0, 0.7047) : vec4(0.4550, 0.9162, 0.9162, 0.4550);
}

void main() {
    ivec2 texel = ivec2(gl_FragCoord.xy);
    float depth = texelFetch(depths, texel, 0).r;
    float slope = abs(dFdx(depth)) + abs(dFdy(depth));
    // one over the distance is linear in depth
    if (depth == 0.0 || unclip[2][3] * depth + unclip[3][3] < 1.0 / GONE) discard;
    float unlike = 1.0 / (depth * 0.002 + slope * 2.0);
    vec4 across = bell(texel.x);
    vec4 down = bell(texel.y);
    // the nearest four by four, which have the pattern's every turn once
    ivec2 first = (texel + 1) / 2 - 2;
    vec2 size = vec2(textureSize(occlusion, 0));
    float taken = 0.0;
    float total = 0.0;
    for (int i = 0; i < 4; i++) {
        ivec2 at = ivec2(i & 1, i >> 1) * 2;
        // of the second row the left and the right one, then of the first the right and the left
        uvec4 found = textureGather(occlusion, vec2(first + at + 1) / size);
        vec2 one = unpackHalf2x16(found.x);
        vec2 two = unpackHalf2x16(found.y);
        vec2 three = unpackHalf2x16(found.z);
        vec2 four = unpackHalf2x16(found.w);
        vec4 apart = (vec4(one.y, two.y, three.y, four.y) - depth) * unlike;
        vec4 weights = vec4(across[at.x], across[at.x + 1], across[at.x + 1], across[at.x])
                * vec4(down[at.y + 1], down[at.y + 1], down[at.y], down[at.y]) / (1.0 + apart * apart);
        taken += dot(weights, vec4(one.x, two.x, three.x, four.x));
        total += dot(weights, vec4(1.0));
    }
    result = vec4(0.0, 0.0, 0.0, 1.0 - taken / total);
}
