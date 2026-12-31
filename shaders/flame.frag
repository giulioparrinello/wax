#version 300 es
precision highp float;
in vec2 vQ;
in vec2 vP;
flat in mediump float vSeen;
uniform mediump sampler2D uMask1;
uniform float uGlowing;  // 1: its glow and the smoke, 0: the flame itself, which hides behind the turntable
uniform vec4 uF;         // time, brightness, sideways lean, softness (out of focus)
uniform vec3 uTintF;
uniform float uSmoke;
out vec4 o;

float hash(float n) { return fract(sin(n) * 43758.5453); }
float noise(float x) { float i = floor(x), f = fract(x); f = f * f * (3.0 - 2.0 * f); return mix(hash(i), hash(i + 1.0), f); }

void main() {
    vec2 q = vQ;
    float y = q.y, t = uF.x;
    float yy = clamp(y, 0.0, 1.0);
    vec3 c = vec3(0.0);
    // most of the quad is only glow: the flame itself is worked out where it can be
    if (uGlowing < 0.5 && uF.y > 0.001 && abs(q.x) < 0.45 + uF.w * 3.0 && y > -0.2 - uF.w * 2.0 && y < 1.2 + uF.w * 2.0) {
        float bend = uF.z * yy * yy + (noise(t * 2.3 - y * 2.0) - 0.5) * 0.07 * yy * yy;
        float x = q.x - bend;
        // teardrop: round at the bottom, drawn out to a point
        float w = 0.200 * pow(max(sin(3.14159 * pow(yy, 0.62)), 0.0), 0.85) * (1.0 - 0.30 * yy) + 0.004;
        float soft = mix(0.035, 0.02, yy) + uF.w;
        float d = abs(x) / (w + uF.w);
        float in_y = smoothstep(-soft, soft * 1.2, y) * (1.0 - smoothstep(1.0 - 0.10 - soft, 1.0 + soft * 0.6, y));
        float body = (1.0 - smoothstep(1.0 - soft * 5.0, 1.0 + soft * 2.2, d)) * in_y;
        float core = exp(-d * d * 1.7) * smoothstep(0.10, 0.42, y) * (1.0 - smoothstep(0.62, 1.02, y));
        float dark = exp(-pow(x / 0.045, 2.0)) * exp(-pow((y - 0.10) / 0.10, 2.0));       // unburnt vapour at the wick
        float blue = body * exp(-y * 9.0);
        c = body * mix(vec3(1.0, 0.50, 0.14), vec3(1.0, 0.70, 0.32), smoothstep(0.1, 0.5, y)) * (0.50 + 0.60 * smoothstep(0.05, 0.35, y));
        c += core * vec3(1.0, 0.90, 0.66) * 1.05;
        c *= 1.0 - 0.55 * dark;
        c += blue * vec3(0.06, 0.14, 0.42);
        c *= uF.y * uTintF * (1.0 - texture(uMask1, vP).r);
    }
    if (uGlowing > 0.5 && uF.y > 0.001) {
        // glow in the air and in the eye
        float r = length(vec2(q.x * 1.05, (y - 0.48) * 0.86));
        c = vec3(1.0, 0.56, 0.22) * (0.26 * exp(-r * 3.2) + 0.10 * exp(-r * 1.15)) * smoothstep(3.4, 1.6, r);
        c *= uF.y * uTintF * vSeen;
    }
    if (uGlowing > 0.5 && uSmoke > 0.001) {
        // a thread of smoke after blowing it out
        float h = max(y, 0.0), s = 0.018 + 0.05 * h;
        float cx = (noise(h * 2.2 - t * 0.9) - 0.5) * 0.34 * h + (noise(h * 6.0 - t * 1.7 + 9.0) - 0.5) * 0.10 * h;
        float k = exp(-pow((q.x - cx) / s, 2.0)) * smoothstep(0.02, 0.12, y) * exp(-h * 0.9) * step(0.0, y);
        c += vec3(0.55, 0.58, 0.64) * k * 0.20 * uSmoke;
    }
    o = vec4(min(c, 1.0), 1.0);
}
