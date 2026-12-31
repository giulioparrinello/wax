#version 300 es
// Full screen triangle. uCrop = scale.xy, offset.xy: the part of the plate that is on screen.
precision highp float;
uniform vec4 uCrop;
uniform float uFlip;          // -1 when drawing into a texture, so that every texture has its top row first
out vec2 vUv;
void main() {
    vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
    vUv = p * uCrop.xy + uCrop.zw;
    gl_Position = vec4(p.x * 2.0 - 1.0, (1.0 - p.y * 2.0) * uFlip, 0.0, 1.0);
}
