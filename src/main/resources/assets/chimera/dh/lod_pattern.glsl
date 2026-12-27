// a 4x4 ordered pattern, 0 to 15/16
float pattern(uvec2 pixel) {
    uint across = (pixel.x ^ pixel.y) & 3u;
    uint down = pixel.y & 3u;
    uint order = (across & 1u) << 3 | (down & 1u) << 2 | (across & 2u) | down >> 1;
    return float(order) / 16.0;
}
