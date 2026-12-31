#version 300 es
// The halo around the lit globe: light in the air and in the lens. The globe fills the circle of radius 0.5.
precision highp float;
in vec2 vQ;
uniform vec3 uGlow;
out vec4 o;
void main() {
    float r = length(vQ - vec2(0.0, 0.5)), d = max(r - 0.5, 0.0);
    float edge = smoothstep(0.42, 0.52, r);
    vec3 c = uGlow * (0.34 * exp(-d * 5.5) + 0.13 * exp(-d * 1.7)) * mix(0.25, 1.0, edge) * smoothstep(3.4, 1.4, r);
    o = vec4(min(c, 1.0), 1.0);
}
