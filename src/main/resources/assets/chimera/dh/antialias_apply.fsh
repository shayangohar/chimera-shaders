#version 460

// Lays what antialias.fsh came to over the world where there are LODs, a little sharper than it is.

layout(std140, binding = 0) uniform LodAntiAliasing {
    mat4 before;
    vec2 pixel;
    float kept;
    float sharpness;
};
layout(binding = 1) uniform sampler2D smoothed;

layout(location = 0) out vec4 result;

vec3 colour(float x, float y) {
    return textureLod(smoothed, (gl_FragCoord.xy + vec2(x, y)) / vec2(textureSize(smoothed, 0)), 0.0).rgb;
}

void main() {
    vec4 here = texelFetch(smoothed, ivec2(gl_FragCoord.xy), 0);
    if (here.a == 0.0) discard;
    vec3 left = colour(-1.0, 0.0);
    vec3 right = colour(1.0, 0.0);
    vec3 up = colour(0.0, -1.0);
    vec3 down = colour(0.0, 1.0);
    vec3 least = min(here.rgb, min(min(left, right), min(up, down)));
    vec3 most = max(here.rgb, max(max(left, right), max(up, down)));
    vec3 sharp = here.rgb + (here.rgb - (left + right + up + down) * 0.25) * sharpness;
    result = vec4(clamp(sharp, least, most), 1.0);
}
