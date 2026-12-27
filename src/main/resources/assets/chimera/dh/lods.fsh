#version 460
#include "lod_frame.glsl"
#include "lod_fog.glsl"
#include "lod_pattern.glsl"

const uint WHOLE_TEXTURE = 1u;
const float TILE = 16.0;
const uint TILES_PER_ROW = 256u;

layout(binding = 5) uniform sampler2D atlas;

layout(location = 0) in vec3 position;
layout(location = 1) in vec4 color;
layout(location = 2) in vec2 texCoord;
layout(location = 3) in vec3 inside;
layout(location = 4) flat in uvec2 face;

layout(location = 0) out vec4 result;

// the atlas holds how much lighter or darker than the LOD's colour each texel is: half is the colour itself
vec4 textured(vec4 base) {
    bool whole = (face.y & WHOLE_TEXTURE) != 0u;
    vec2 corner = vec2(face.x % TILES_PER_ROW, face.x / TILES_PER_ROW) * TILE;
    vec2 within = whole ? min(texCoord, 0.999) : fract(texCoord);
    vec2 size = vec2(textureSize(atlas, 0));
    // gradients of the unwrapped coordinate keep the level steady where it wraps
    vec4 texel = textureGrad(atlas, (corner + within * TILE) / size, dFdx(texCoord) * TILE / size,
            dFdy(texCoord) * TILE / size);
    if (whole && texelFetch(atlas, ivec2(corner + within * TILE), 0).a == 0.0) discard;
    base.rgb = mix(base.rgb, min(base.rgb * texel.rgb * 2.0, 1.0), texel.a);
    // see-through faces are as clear as their texture; interpolation can leave a solid one just below 1
    if (base.a < 254.5 / 255.0) base.a = texel.a;
    return base;
}

float random(vec3 cell) {
    uvec3 bits = uvec3(ivec3(cell)) * uvec3(1597334677u, 3812015801u, 2798796415u);
    uint mixed = (bits.x ^ bits.y ^ bits.z) * 1103515245u;
    return float((mixed ^ mixed >> 16) & 0xFFFFu) / 65535.0;
}

// breaks up plain colours, least on dark and bright ones
vec3 grained(vec3 base, float opacity, float away) {
    float brightness = (base.r + base.g + base.b) / 3.0 * 2.0 - 1.0;
    float strength = grain.y * (1.0 - brightness * brightness) * opacity;
    if (grain.z > 0.0) strength *= max(1.0 - away / grain.z, 0.0);
    return clamp(base + (1.0 - base) * strength * (random(floor(inside * grain.x)) * 2.0 - 1.0), 0.0, 1.0);
}

void main() {
    float away = length(position);
    float left = beforeFarPlane(away);
    // interpolation can leave a solid face just below 1
    bool seeThrough = color.a < 254.5 / 255.0;
    // LODs fade in pixel by pixel beyond the near cut, and solid ones out again; the small step makes the last pixel
    // in sixteen go too
    float shown = min(smoothstep(nearCut, nearCut * 1.5, away), seeThrough ? 1.0 : left);
    if (shown <= pattern(uvec2(gl_FragCoord.xy)) + 0.001) discard;
    result = color;
    if (face.x != 0u) result = textured(result);
    else if (grain.w != 0.0) result.rgb = grained(result.rgb, result.a, away);
    result.rgb = fogged(result.rgb, position);
    if (seeThrough) result.a *= left;
}
