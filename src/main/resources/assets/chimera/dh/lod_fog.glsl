// Distant Horizons' fog, which takes the place of the game's (LodFrameValues)

float thickness(int falloff, vec4 shape, float density, float at) {
    float along = (at - shape.x) * shape.y;
    float dense = max(along, 0.0) * density;
    float share = falloff == 0 ? clamp(along, 0.0, 1.0) : 1.0 - exp(falloff == 1 ? -dense : -dense * dense);
    return shape.z + shape.w * share;
}

// the modes are EDhApiHeightFogMixMode's
float fogThickness(vec3 position) {
    int mode = fogKind.z;
    float away = mode == 0 ? length(position) : length(position.xz);
    float far = thickness(fogKind.x, farFog, fogScale.x, away * fogScale.z);
    if (mode < 2) return far;
    float up = position.y - fogBase;
    float reach = fogKind.w == 3 ? abs(up) : fogKind.w == 2 ? -up : up;
    float height = thickness(fogKind.y, heightFog, fogScale.y, reach * fogScale.w);
    float either = 1.0 - (1.0 - far) * (1.0 - height);
    switch (mode) {
        case 2: return max(far, height);
        case 3: return far + height;
        case 4: return far * height;
        case 5: return either;
        case 6: return far + max(far, height);
        case 7: return far + far * height;
        case 8: return far + either;
        default: return (far + height) * 0.5;
    }
}

// how much of an LOD is left at a distance: it gives way to the sky before the far plane would cut it off
float beforeFarPlane(float away) {
    return 1.0 - smoothstep(farFade.x, farFade.y, away);
}

vec3 fogged(vec3 base, vec3 position) {
    if (fogColor.a == 0.0) return base;
    return mix(base, fogColor.rgb, clamp(fogThickness(position), 0.0, 1.0));
}
