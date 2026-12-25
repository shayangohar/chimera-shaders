#version 120e
uniform sampler2D texture;

void main() {
    vec4 albedo = texture2D(texture, gl_TexCoord[0].st);
    gl_FragColor = vec4(albedo.rgb * gl_Color.rgb * vec3(0.85, 1.0, 0.55), albedo.a);
}
