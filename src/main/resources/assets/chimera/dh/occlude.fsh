#version 460
#include "lod_occlusion.glsl"

// Takes from each LOD pixel what occlusion.fsh found round it and occlusion_smooth.fsh smoothed.

layout(binding = 1) uniform sampler2D depths;
layout(binding = 2) uniform usampler2D occlusion;

layout(location = 0) out vec4 result; // alpha is what is left of the colour

void main() {
    ivec2 texel = ivec2(gl_FragCoord.xy);
    // each lies round the corner before its cell, so these four are the nearest
    uvec4 found = textureGather(occlusion, vec2(texel / 2 + 1) / vec2(textureSize(occlusion, 0)));
    // most of the ground is open: no share in any low half
    if (((found.x | found.y | found.z | found.w) & 0xFFFFu) == 0u) discard;
    float depth = texelFetch(depths, texel, 0).r;
    if (depth == 0.0) discard;
    vec4 shares;
    vec4 weights;
    readFour(found, depth, shares, weights);
    vec2 on = 0.25 + 0.5 * vec2(texel & 1); // from the left ones to the right, and from the upper to the lower
    weights *= vec4(1.0 - on.x, on.x, on.x, 1.0 - on.x) * vec4(on.y, on.y, 1.0 - on.y, 1.0 - on.y);
    result = vec4(0.0, 0.0, 0.0, 1.0 - dot(weights, shares) / dot(weights, vec4(1.0)));
}
