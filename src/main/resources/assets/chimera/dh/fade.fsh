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
    int off; // 1 where LODs are drawn a part of a pixel off, so that their edges move
};
layout(binding = 1) uniform sampler2D lods; // the world as it was when only they were in it
layout(binding = 2) uniform sampler2D lodDepth; // 0 where there are none
layout(binding = 3) uniform sampler2D gameDepth;

layout(location = 0) out vec4 result;

// whether the sky or a cloud is behind and not LODs' land
bool open(ivec2 texel) {
    float depth = texelFetch(lodDepth, clamp(texel, ivec2(0), textureSize(lodDepth, 0) - 1), 0).r;
    return depth == 0.0 || surfaceAt(fromLods, pixel, texel, depth).y > ceiling;
}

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
        if (off == 0) {
            if (open(texel)) discard;
        } else {
            // an edge that moves would flicker
            int land = 0;
            for (int i = 0; i < 9; i++) if (!open(texel + ivec2(i % 3, i / 3) - 1)) land++;
            share *= float(land) / 9.0;
        }
    }
    result = vec4(texelFetch(lods, texel, 0).rgb, share);
}
