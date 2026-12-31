#version 300 es
// Mixes the reflections of all lights into one small image, four levels of roughness one above the other.
// Folded like an octahedron: the arm finds a direction without trigonometry.
precision highp float;
in vec2 vUv;
uniform sampler2D uP[7];
uniform vec3 uC[7];
uniform float uEk;
out vec4 o;
void main() {
    float level = floor(vUv.y * 4.0);
    vec2 e = (vec2(vUv.x, vUv.y * 4.0 - level) * 64.0 - 0.5) / 63.0 * 2.0 - 1.0;
    vec3 d = vec3(e, 1.0 - abs(e.x) - abs(e.y));
    if (d.z < 0.0) d.xy = (1.0 - abs(d.yx)) * vec2(d.x < 0.0 ? -1.0 : 1.0, d.y < 0.0 ? -1.0 : 1.0);
    d = normalize(d);
    vec2 u = vec2(atan(d.x, d.y) / 6.2831853 + 0.5, (clamp(0.5 - asin(clamp(d.z, -1.0, 1.0)) / 3.14159265, 0.008, 0.992) + level) / 4.0);
    vec3 c = texture(uP[0], u).rgb * uC[0] + texture(uP[1], u).rgb * uC[1] + texture(uP[2], u).rgb * uC[2]
           + texture(uP[3], u).rgb * uC[3] + texture(uP[4], u).rgb * uC[4] + texture(uP[5], u).rgb * uC[5]
           + texture(uP[6], u).rgb * uC[6];
    o = vec4(sqrt(c / (c + uEk)), 1.0);
}
