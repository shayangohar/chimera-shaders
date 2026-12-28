// Where the surface in a pixel lies, in blocks from the camera. back leads out of clip space; pixel is the size of
// one in it, its y below 0 where rows go down.
vec3 surfaceAt(mat4 back, vec2 pixel, ivec2 texel, float depth) {
    vec4 from = back * vec4((vec2(texel) + 0.5) * pixel - sign(pixel), depth, 1.0);
    return from.xyz / from.w;
}
