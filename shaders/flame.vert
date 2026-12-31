#version 300 es
// A quad around the flame. vQ.y runs from the wick (0) to the tip (1).
precision highp float;
uniform vec4 uBox;       // base xy and up vector xy, in screen units (y down, height = 1)
uniform vec2 uSize;      // half width of the quad, in flame heights; aspect
uniform vec4 uCrop;      // from the screen to the plate
uniform float uNear;     // how near it is: the arm can pass in front
uniform mediump sampler2D uMask1;
out vec2 vQ;
out vec2 vP;             // on the plate
flat out mediump float vSeen;      // of its glow, when the turntable hides it
void main() {
    vec2 p = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1)) * 2.0 - 1.0;
    vQ = vec2(p.x, p.y) * uSize.x + vec2(0.0, 0.5);
    vec2 up = uBox.zw, side = vec2(-up.y, up.x);
    vec2 s = uBox.xy + side * vQ.x + up * vQ.y;
    vP = vec2(s.x / uSize.y, s.y) * uCrop.xy + uCrop.zw;
    vec2 c = uBox.xy + up * 0.5;
    vSeen = 1.0 - 0.8 * textureLod(uMask1, vec2(c.x / uSize.y, c.y) * uCrop.xy + uCrop.zw, 0.0).r;
    gl_Position = vec4(s.x / uSize.y * 2.0 - 1.0, 1.0 - s.y * 2.0, uNear, 1.0);
}
