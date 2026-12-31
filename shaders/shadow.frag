#version 300 es
// Soft shadows of the moving arm. For the candle, every frame: shadow times flicker. For the others: lamp, spot and window in y, z, w.
// The arm is three capsules; the closer they pass to the line from the surface to the light, the darker.
precision highp float;
in vec2 vUv;
uniform sampler2D uMask0, uMask1;
uniform mat3 uDisc, uDeck, uWall;        // plate uv -> plane coordinates
uniform float uDiscZ, uDeckZ, uWallY;
uniform vec3 uCapA[3], uCapB[3];
uniform float uCapR[3];
uniform vec4 uLight[4];                  // xyz, size; 0 when it is off
uniform vec4 uBox;                       // the shadows fall inside this part of the plate
#ifdef CANDLE
uniform mediump sampler2D uMove, uMoveB; // how each position of the flame lights the room, at the heights of the candle above and below
uniform mediump float uBurn;
uniform mediump vec3 uFlameW;
#else
uniform mediump sampler2D uBase;         // behind a candle that has burnt down, and where it stood
uniform vec4 uStood, uBaseT;             // that part of the plate; a tile in the image, and the step to the next
#endif
out vec4 o;

float cap(vec3 p, vec3 l, float size, vec3 a, vec3 b, float r) {
    vec3 d = l - p, e = b - a, w = p - a;
    float dd = dot(d, d), ee = dot(e, e), de = dot(d, e), dw = dot(d, w), ew = dot(e, w);
    float den = max(dd * ee - de * de, 1e-9);
    float t = clamp((de * ew - ee * dw) / den, 0.0, 1.0);   // along the light ray
    float s = clamp((ew + t * de) / ee, 0.0, 1.0);                            // along the arm
    t = clamp((s * de - dw) / dd, 0.0, 1.0);
    float dist = length(w + d * t - e * s);
    float pen = size * t + 0.0004;                                            // width of the light seen past the arm
    return smoothstep(r - pen, r + pen, dist);
}

void main() {
    vec4 m0 = texture(uMask0, vUv), m1 = texture(uMask1, vUv), s = vec4(1.0);
#ifndef CANDLE
    if (uStood.z > 0.0) {
        vec2 t = (vUv - uStood.xy) / uStood.zw;
        if (all(greaterThan(t, vec2(0.0))) && all(lessThan(t, vec2(1.0)))) {
            vec2 q = t * uBaseT.xy + uBaseT.zw * vec2(1.0, 1.0);
            if (texture(uBase, q + vec2(uBaseT.z, 0.0)).g > 0.3) m1 = vec4(texture(uBase, q).rgb, 1.0);      // turntable, wall
        }
    }
#endif
    if (all(greaterThan(vUv, uBox.xy)) && all(lessThan(vUv, uBox.zw))) {
        vec3 h, p;
        float on = 1.0;
        if (m0.g + m0.b > 0.4) { h = uDisc * vec3(vUv, 1.0); p = vec3(h.xy / h.z, uDiscZ); }
        else if (m1.g > 0.4) { h = uWall * vec3(vUv, 1.0); p = vec3(h.x / h.z, uWallY, h.y / h.z); }
        else { h = uDeck * vec3(vUv, 1.0); p = vec3(h.xy / h.z, uDeckZ); on = step(0.4, m1.r); }
        if (on > 0.5) {
#ifdef CANDLE
            for (int c = 0; c < 3; c++) s.x *= cap(p, uLight[0].xyz, uLight[0].w, uCapA[c], uCapB[c], uCapR[c]);
#else
            for (int i = 1; i < 4; i++) if (uLight[i].w > 0.0) for (int c = 0; c < 3; c++) s[i] *= cap(p, uLight[i].xyz, uLight[i].w, uCapA[c], uCapB[c], uCapR[c]);
#endif
        }
    }
#ifdef CANDLE
    s.x *= dot(mix(texture(uMove, vUv).rgb, texture(uMoveB, vUv).rgb, uBurn), uFlameW);
#else
    s.x = clamp((m1.g + m0.r) * (1.0 - max(max(m0.g, m0.b), m1.r)), 0.0, 1.0);         // record and turntable lie flat, the rest stands
#endif
    o = s;
}
