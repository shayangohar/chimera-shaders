// what occlusion.fsh and occlusion_smooth.fsh leave: a share and a depth in one number
const float NEAR_IN_DEPTH = 0.02; // depths this far apart, in parts of the pixel's, count half as much

// the shares of four neighbours, and how much each counts for a pixel of this depth
void readFour(uvec4 found, float depth, out vec4 shares, out vec4 weights) {
    vec2 one = unpackHalf2x16(found.x);
    vec2 two = unpackHalf2x16(found.y);
    vec2 three = unpackHalf2x16(found.z);
    vec2 four = unpackHalf2x16(found.w);
    shares = vec4(one.x, two.x, three.x, four.x);
    vec4 apart = (vec4(one.y, two.y, three.y, four.y) - depth) / (depth * NEAR_IN_DEPTH);
    weights = 1.0 / (1.0 + apart * apart);
}
