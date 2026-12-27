// what holds for a whole frame of LODs without a shader pack (LodFrameValues)
layout(std140, binding = 0) uniform LodFrame {
    mat4 clip; // from the camera's position to reversed depth, 0 at the far plane
    vec4 fogColor; // alpha is 0 without fog
    vec4 farFog; // start, one over the length, least and most less least, in parts of the LOD distance
    vec4 heightFog; // the same in parts of the world's height
    vec4 fogScale; // density of either, one over the LOD distance and the world's height
    ivec4 fogKind; // falloff of either, how they mix, and which way height fog grows: 1 up, 2 down
    float fogBase; // where height fog starts, from the camera
    float cameraHeight;
    float globe; // radius, 0 for a flat world
    float nearCut; // nearer LODs give way to the game's own terrain
    vec4 grain; // steps a block, strength, distance it is gone at or 0, and 1 when on
    mat4 unclip; // the way back from clip
    vec2 pixel; // one's size in clip space, its y below 0 where rows go down
    vec2 farFade; // where LODs begin to give way to the sky, and where they are gone
};
