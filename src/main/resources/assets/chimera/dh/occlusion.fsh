#version 460
#include "lod_frame.glsl"
#include "lod_fog.glsl"
#include "lod_surface.glsl"

// How much light LODs take from each other, for each cell of two by two pixels (LodOcclusion). Each of the four looks
// at three places of its own, which lie the same way round every cell: were they turned from cell to cell, that
// pattern would stand still on the screen and crawl over the ground as the camera moves. Reach and distance are Distant
// Horizons' own.

const float REACH = 4.0; // in blocks
const float GONE = 1600.0;
const float LEVEL = 0.04; // what rises less than this is the same surface
const float DEEPEST = 0.2;
const float MOST = 0.75;
const float ALIKE = 0.02; // depths this far apart, in parts of the nearer, count half as much
const vec4 X = vec4(0.0, 1.0, 1.0, 0.0); // where the four lie, in textureGather's order
const vec4 Y = vec4(1.0, 1.0, 0.0, 0.0);

layout(binding = 1) uniform sampler2D depths;

layout(location = 0) out uint result; // two halves: the share that is taken, and the cell's nearest depth

// a point is ray / w, where the ray is linear in the pixel and w in depth: all is worked out along the cell's ray and
// a pixel's step to the right and down, for the four at once
float perDepth;
float atFarPlane;
vec2 texelSize;
vec4 left;
vec4 top;
vec2 reach; // in pixels
vec3 squares; // the three's lengths
vec2 slants; // twice the ray along the other two
vec4 away; // 1 / w
vec4 normalRay;
vec4 normalRight;
vec4 normalDown;

// of the four round a corner between pixels, as one alone would jump from step to step of a slope
float meanDepth(float x, float y) {
    return dot(textureGather(depths, vec2(x, y)), vec4(0.25));
}

// what stands in the way of each of the four at a place of its own, given in parts of the reach
vec4 taken(vec4 x, vec4 y) {
    x = round(x * reach.x) + 0.5;
    y = round(y * reach.y) + 0.5;
    vec4 u = x * texelSize.x + left;
    vec4 v = y * texelSize.y + top;
    vec4 depth = vec4(meanDepth(u.x, v.x), meanDepth(u.y, v.y), meanDepth(u.z, v.z), meanDepth(u.w, v.w));
    vec4 there = 1.0 / (perDepth * depth + atFarPlane);
    vec4 on = there - away;
    x *= there;
    y *= there;
    vec4 square = on * (squares.x * on + slants.x * x + slants.y * y) + squares.y * x * x + squares.z * y * y;
    vec4 inverse = inversesqrt(max(square, 1e-6));
    vec4 rise = (normalRay * on + normalRight * x + normalDown * y) * inverse;
    return max(rise - LEVEL, 0.0) * max(1.0 - square * inverse / REACH, 0.0);
}

// from the steps to the next pixel and to the next row
void findNormals(vec3 ray, vec3 right, vec3 down, vec4 next, vec4 below) {
    vec4 nextRay = next - away;
    vec4 nextRight = X * nextRay + next;
    vec4 nextDown = Y * nextRay;
    vec4 belowRay = below - away;
    vec4 belowRight = X * belowRay;
    vec4 belowDown = Y * belowRay + below;
    normalRay = nextRight * belowDown - nextDown * belowRight;
    normalRight = nextDown * belowRay - nextRay * belowDown;
    normalDown = nextRay * belowRight - nextRight * belowRay;
    vec3 a = cross(right, down);
    vec3 b = cross(down, ray);
    vec3 c = cross(ray, right);
    vec4 square = normalRay * (dot(a, a) * normalRay + 2.0 * (dot(a, b) * normalRight + dot(a, c) * normalDown))
            + normalRight * (dot(b, b) * normalRight + 2.0 * dot(b, c) * normalDown)
            + dot(c, c) * normalDown * normalDown;
    // of length 1, and towards the camera
    vec4 scale = -sign(normalRay) * abs(dot(ray, a)) * inversesqrt(max(square, 1e-20));
    normalRay *= scale;
    normalRight *= scale;
    normalDown *= scale;
}

void main() {
    vec2 size = vec2(textureSize(depths, 0));
    ivec2 texel = min(ivec2(gl_FragCoord.xy) * 2, ivec2(size) - 2);
    vec2 first = vec2(texel);
    texelSize = 1.0 / size;
    vec4 depth = textureGather(depths, (first + 1.0) * texelSize);
    float nearest = max(max(depth.x, depth.y), max(depth.z, depth.w));
    result = packHalf2x16(vec2(0.0, nearest));
    if (nearest == 0.0) return;
    vec3 here = surfaceAt(unclip, pixel, texel, nearest);
    float strength = 1.0 - length(here) / GONE;
    if (fogColor.a != 0.0) strength *= 1.0 - clamp(fogThickness(here), 0.0, 1.0);
    if (strength <= 0.0) return;

    perDepth = unclip[2][3];
    atFarPlane = unclip[3][3];
    away = 1.0 / (perDepth * depth + atFarPlane);
    float w = perDepth * nearest + atFarPlane;
    vec3 ray = here * w;
    vec3 right = unclip[0].xyz * pixel.x;
    vec3 down = unclip[1].xyz * pixel.y;
    vec4 beside = textureGather(depths, (first + vec2(3.0, 1.0)) * texelSize);
    vec4 under = textureGather(depths, (first + vec2(1.0, 3.0)) * texelSize);
    vec4 next = vec4(depth.y, beside.x, beside.w, depth.z);
    vec4 below = vec4(under.w, under.z, depth.y, depth.x);
    findNormals(ray, right, down, 1.0 / (perDepth * next + atFarPlane), 1.0 / (perDepth * below + atFarPlane));

    squares = vec3(dot(ray, ray), dot(right, right), dot(down, down));
    slants = 2.0 * vec2(dot(ray, right), dot(ray, down));
    left = (first.x + X + 0.5) * texelSize.x;
    top = (first.y + Y + 0.5) * texelSize.y;
    // no farther than the picture's edge
    reach = min(REACH * w * inversesqrt(squares.yz), max(min(first, size - first - 4.0), 0.0));
    // twelve directions, a twelfth of a turn apart. Near places can take the most, so there are more of them and each
    // counts for less
    vec4 sum = vec4(0.5108, 0.5620, 0.5345, 0.5941)
            * taken(vec4(0.0211, 0.0, -0.0646, 0.0), vec4(0.0, 0.1102, 0.0, -0.1584));
    sum += vec4(0.8165, 0.6794, 0.7385, 0.6325)
            * taken(vec4(-0.1938, -0.2286, 0.1615, 0.1814), vec4(0.3357, -0.1320, -0.2797, 0.1047));
    sum += vec4(1.0954, 2.4495, 0.9258, 1.4142)
            * taken(vec4(-0.2718, 0.6892, 0.2300, -0.5598), vec4(-0.4707, -0.3979, 0.3983, 0.3232));

    vec4 apart = (depth - nearest) / (nearest * ALIKE);
    vec4 like = vec4(greaterThan(min(depth, min(next, below)), vec4(0.0))) / (1.0 + apart * apart);
    // where the next pixel is of something else, the step there says nothing of how a pixel's own surface lies
    vec4 jump = max(abs(next - depth), abs(below - depth)) / max(depth * ALIKE, 1e-12);
    like /= 1.0 + jump * jump;
    float share = dot(smoothstep(0.0, DEEPEST, sum / 3.0), like) / max(dot(like, vec4(1.0)), 0.001);
    result = packHalf2x16(vec2(share * MOST * strength, nearest));
}
