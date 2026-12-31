#version 300 es
// The sleeve on its way, and the shadow it casts ahead.
precision highp float;
uniform mat3 uPlace;             // from the place of the sleeve, 0..1, to the plate
uniform vec4 uCrop, uEdge;
uniform vec2 uAt;
out vec3 vH;
out vec2 vC;
void main() {
    vC = mix(vec2(-0.04), vec2(1.04 + uEdge.z, 1.04), vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1)));
    vH = uPlace * vec3(vC + uAt, 1.0);
    vec2 s = (vH.xy / vH.z - uCrop.zw) / uCrop.xy;
    gl_Position = vec4(vec2(s.x * 2.0 - 1.0, 1.0 - s.y * 2.0) * vH.z, 0.0, vH.z);
}
