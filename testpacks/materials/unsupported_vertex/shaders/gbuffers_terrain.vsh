#version 120
attribute float mc_Entity;
attribute mat4 at_tangent;
varying vec4 color;

void main() {
    gl_Position = ftransform();
    color = gl_Color;
    float unsupportedNormal = at_tangent[0].x;
    color.rgb += unsupportedNormal * 0.0;
}
