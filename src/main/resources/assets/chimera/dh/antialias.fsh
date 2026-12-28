#version 460

// Mixes a frame of LODs, drawn a part of a pixel off, with what the frames before it came to (LodAntiAliasing).

layout(std140, binding = 0) uniform LodAntiAliasing {
    mat4 before; // from this frame's clip space to the last one's, neither of them off
    vec2 pixel; // one's size in clip space, its y below 0 where rows go down
    float kept; // how much stays of the frames before, 0 without any
};
layout(binding = 1) uniform sampler2D world;
layout(binding = 2) uniform sampler2D depths; // 0 where there are no LODs
layout(binding = 3) uniform sampler2D history;

layout(location = 0) out vec4 result; // alpha is 0 away from LODs, where the world stays as it is

vec2 size;

// brightness, then hue: how orange over blue, and how green
vec3 split(vec3 rgb) {
    return vec3(dot(rgb, vec3(0.25, 0.5, 0.25)), 0.5 * (rgb.r - rgb.b), dot(rgb, vec3(-0.25, 0.5, -0.25)));
}

vec3 joined(vec3 parts) {
    float rest = parts.x - parts.z;
    return vec3(rest + parts.y, parts.x + parts.z, rest - parts.y);
}

vec3 colour(float x, float y) {
    return textureLod(world, (gl_FragCoord.xy + vec2(x, y)) / size, 0.0).rgb;
}

// by Catmull-Rom's curve, as a straight one blurs what moves; the corners weigh next to nothing and are left out
vec3 historyAt(vec2 place) {
    // a picture that stands still needs none
    if (all(lessThan(abs(place - gl_FragCoord.xy), vec2(0.01)))) return texelFetch(history, ivec2(place), 0).rgb;
    vec2 middle = floor(place - 0.5) + 0.5;
    vec2 f = place - middle;
    vec2 first = f * (-0.5 + f * (1.0 - 0.5 * f));
    vec2 second = 1.0 + f * f * (-2.5 + 1.5 * f);
    vec2 third = f * (0.5 + f * (2.0 - 1.5 * f));
    vec2 last = f * f * (-0.5 + 0.5 * f);
    vec2 both = second + third;
    vec2 low = (middle - 1.0) / size;
    vec2 between = (middle + third / both) / size;
    vec2 high = (middle + 2.0) / size;
    vec4 sum = vec4(textureLod(history, between, 0.0).rgb, 1.0) * both.x * both.y;
    sum += vec4(textureLod(history, vec2(between.x, low.y), 0.0).rgb, 1.0) * both.x * first.y;
    sum += vec4(textureLod(history, vec2(low.x, between.y), 0.0).rgb, 1.0) * first.x * both.y;
    sum += vec4(textureLod(history, vec2(high.x, between.y), 0.0).rgb, 1.0) * last.x * both.y;
    sum += vec4(textureLod(history, vec2(between.x, high.y), 0.0).rgb, 1.0) * both.x * last.y;
    return sum.rgb / sum.a;
}

void main() {
    size = vec2(textureSize(world, 0));
    // the nearest LOD round the pixel, as an edge moves with what is in front
    float nearest = 0.0;
    vec2 off = vec2(0.0);
    for (int i = 0; i < 2; i++) {
        vec2 corner = vec2(i) - 0.5;
        vec4 four = textureGather(depths, (gl_FragCoord.xy + corner) / size);
        float most = max(max(four.x, four.y), max(four.z, four.w));
        if (most <= nearest) continue;
        nearest = most;
        off = corner + (four.x == most ? vec2(-0.5, 0.5) : four.y == most ? vec2(0.5)
                : four.z == most ? vec2(0.5, -0.5) : vec2(-0.5));
    }
    vec3 here = colour(0.0, 0.0);
    result = vec4(here, 0.0);
    if (nearest == 0.0) return;
    result.a = 1.0;
    vec2 at = (gl_FragCoord.xy + off) * pixel - sign(pixel);
    vec4 was = before * vec4(at, nearest, 1.0);
    vec2 place = gl_FragCoord.xy + (was.xy / was.w - at) / pixel;
    if (kept == 0.0 || was.w <= 0.0 || any(lessThan(place, vec2(0.0))) || any(greaterThan(place, size))) return;
    // what came before has to be a mix of what is round here now, or it would leave a trail; by brightness and hue, as
    // red, green and blue by themselves would let through tints
    vec3 now = split(here);
    vec3 least = now;
    vec3 most = now;
    vec3 sum = now;
    vec3 squares = now * now;
    for (int i = 0; i < 4; i++) {
        float side = float(i & 1) * 2.0 - 1.0;
        vec3 other = split(i < 2 ? colour(side, 0.0) : colour(0.0, side));
        least = min(least, other);
        most = max(most, other);
        sum += other;
        squares += other * other;
    }
    vec3 mean = sum / 5.0;
    vec3 spread = sqrt(max(squares / 5.0 - mean * mean, 0.0)) * 1.25;
    vec3 old = clamp(split(historyAt(place)), max(least, mean - spread), min(most, mean + spread));
    result.rgb = joined(mix(now, old, kept));
}
