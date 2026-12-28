#version 460
#include "lod_surface.glsl"

// Lays the LODs over what the game drew, more so with distance, so that its terrain has no edge (LodFade).

layout(std140, binding = 0) uniform LodFade {
    mat4 fromLods; // out of clip space, for either depth
    mat4 fromGame;
    vec2 pixel;
    float start; // in blocks from the camera
    float end;
    float ceiling; // clouds are above it, from the camera's height
    int lodsOnly;
};
layout(binding = 1) uniform sampler2D lods; // the world as it was when only they were in it
layout(binding = 2) uniform sampler2D lodDepth; // 0 where there are none
layout(binding = 3) uniform sampler2D gameDepth;

layout(location = 0) out vec4 result;

void main() {
    ivec2 texel = ivec2(gl_FragCoord.xy);
    float share = 1.0;
    if (lodsOnly == 0) {
        float depth = texelFetch(gameDepth, texel, 0).r;
        // nothing of the game's
        if (depth == 1.0) discard;
        share = smoothstep(start, end, length(surfaceAt(fromGame, pixel, texel, depth)));
        if (share == 0.0) discard;
        // the edge of a mountain stays whole against the sky and the clouds
        float behind = texelFetch(lodDepth, texel, 0).r;
        if (behind == 0.0 || surfaceAt(fromLods, pixel, texel, behind).y > ceiling) discard;
    }
    result = vec4(texelFetch(lods, texel, 0).rgb, share);
}
