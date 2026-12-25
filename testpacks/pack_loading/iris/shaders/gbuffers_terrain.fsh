#version 120e
/* DRAWBUFFERS:0 */
uniform sampler2D texture;

void main() {
    vec4 albedo = texture2D(texture, gl_TexCoord[0].st);
    gl_FragColor = vec4(albedo.rgb * gl_Color.rgb * vec3(0.35, 0.95, 0.75), albedo.a);
}
