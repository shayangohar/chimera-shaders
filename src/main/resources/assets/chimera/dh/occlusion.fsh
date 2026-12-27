#version 460
#include "lod_frame.glsl"
#include "lod_fog.glsl"
#include "lod_surface.glsl"
#include "lod_pattern.glsl"

// How much light LODs take from each other, for every other pixel of every other row (LodOcclusion). Reach and
// strength are Distant Horizons' own.

const int SAMPLES = 6;
const float REACH = 4.0; // in blocks
const float GONE = 1600.0;
const float LEVEL = 0.02; // what rises less than this is the same surface
const float DEEPEST = 0.2;
const float MOST = 0.75;
const float TURN = 6.2831853;
const mat2 GOLDEN = mat2(-0.7373688, 0.6754903, -0.6754903, -0.7373688); // turns by the golden angle

layout(binding = 1) uniform sampler2D depths;

layout(location = 0) out uint result; // two halves: the share that is taken, and the pixel's depth

float depthAt(ivec2 texel) {
    bool outside = any(lessThan(texel, ivec2(0))) || any(greaterThanEqual(texel, textureSize(depths, 0)));
    return outside ? 0.0 : texelFetch(depths, texel, 0).r;
}

// to the next pixel, or from the last one where the LODs end
vec3 along(ivec2 texel, ivec2 way, vec3 here) {
    float after = depthAt(texel + way);
    if (after != 0.0) return surfaceAt(unclip, pixel, texel + way, after) - here;
    float before = depthAt(texel - way);
    return before == 0.0 ? vec3(0.0) : here - surfaceAt(unclip, pixel, texel - way, before);
}

void main() {
    ivec2 texel = min(ivec2(gl_FragCoord.xy) * 2, textureSize(depths, 0) - 1);
    float depth = depthAt(texel);
    result = packHalf2x16(vec2(0.0, depth));
    if (depth == 0.0) return;
    vec3 here = surfaceAt(unclip, pixel, texel, depth);
    float strength = 1.0 - length(here) / GONE;
    if (fogColor.a != 0.0) strength *= 1.0 - clamp(fogThickness(here), 0.0, 1.0);
    if (strength <= 0.0) return;
    vec3 normal = cross(along(texel, ivec2(1, 0), here), along(texel, ivec2(0, 1), here));
    if (normal == vec3(0.0)) return;
    normal = normalize(faceforward(normal, here, normal));

    mat4 rows = transpose(clip);
    vec2 pixelsPerBlock = vec2(length(rows[0].xyz), length(rows[1].xyz))
            / (dot(rows[3], vec4(here, 1.0)) * abs(pixel));
    float start = pattern(uvec2(gl_FragCoord.xy)) * TURN;
    vec2 towards = vec2(cos(start), sin(start));
    float taken = 0.0;
    int found = 0;
    for (int i = 1; i <= SAMPLES; i++) {
        ivec2 other = texel + ivec2(round(towards * pixelsPerBlock * (REACH * float(i) / float(SAMPLES))));
        towards = GOLDEN * towards;
        float otherDepth = depthAt(other);
        if (otherDepth == 0.0) continue;
        vec3 way = surfaceAt(unclip, pixel, other, otherDepth) - here;
        float blocks = max(length(way), 0.001);
        taken += max(dot(normal, way) / blocks - LEVEL, 0.0) * max(1.0 - blocks / REACH, 0.0);
        found++;
    }
    float share = smoothstep(0.0, DEEPEST, taken / float(max(found, 1))) * MOST * strength;
    result = packHalf2x16(vec2(share, depth));
}
