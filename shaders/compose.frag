#version 300 es
// Every frame: still lights + candle, the record turning, then film response.
precision highp float;
precision mediump sampler2D;
precision mediump sampler3D;
#ifdef SLEEVE
// The sleeve of the next record slides in front of the last one. Same light and same film as the room.
in vec3 vH;
in vec2 vC;                                        // on the sleeve, 0..1
uniform vec2 uAt;                                  // how far it still is from its place, in sleeves
uniform vec4 uEdge;                                // softness of the edges across and along, width and depth of the shadow it casts
uniform mediump vec2 uSoft;                        // blur of the movement, presence
vec2 vUv;
#else
in vec2 vUv;
#endif
uniform sampler2D uStill, uCandle, uFlick, uMask0, uLabel, uLabelOld, uSheen, uNoise;
uniform sampler3D uLut;
uniform mediump float uKc, uSk, uLabelMix;
uniform mediump vec3 uCandleC;
uniform mat3 uDisc;                                // plate uv -> record plane
uniform vec4 uRec;                                 // spindle xy, record radius, label radius
uniform vec2 uRot;                                 // cos, sin of the record angle
uniform mediump vec3 uFilm;                        // exposure, black point as scale and offset
uniform mediump vec2 uVig;                         // vignette amount, fade
uniform vec2 uSeed;                                // where the grain starts in this frame
#ifdef SKY
uniform sampler2D uWindow, uPane;                  // window light, what the weather does to it: see pane.frag
uniform vec4 uOut;                                 // weather; time; curve of the window image; strength
uniform mediump vec3 uWindowC;
#endif
out mediump vec4 o;

mediump vec3 dec(mediump vec3 e, mediump float k) { mediump vec3 y = min(e * e, 0.992); return k * y / (1.0 - y); }

/** All the light that reaches a point, already coloured by its surface. */
mediump vec3 light(mediump vec3 still, vec2 uv, mediump vec3 candle) {
    mediump vec3 c = dec(still, uSk) + dec(texture(uCandle, uv).rgb, uKc) * candle;
#ifdef SKY
    c += dec(texture(uWindow, uv).rgb, uOut.z) * uWindowC * (texture(uPane, vUv).r * 4.0);
#endif
    return c;
}

mediump vec3 film(mediump vec3 c) {
    vec3 p = clamp((log2(max(c * uFilm.x, 1e-4)) + 12.47393) / 16.5, 0.0, 1.0);
    c = texture(uLut, p * (31.0 / 32.0) + 0.5 / 32.0).rgb;
    mediump vec2 v = vUv - 0.5;
    c *= 1.0 - uVig.x * smoothstep(0.12, 0.62, dot(v, v) * 1.6);
    c = max(c * uFilm.y - uFilm.z, 0.0) * uVig.y;
    // half a step of noise hides the bands that 8 bits leave in dark gradients; pure black stays black
    mediump float n = texture(uNoise, gl_FragCoord.xy / 128.0 + uSeed).r * 2.0 - 1.0;
    return c + n / 255.0 * step(0.0005, c.r + c.g + c.b);
}

#ifdef SLEEVE
void main() {
    vUv = vH.xy / vH.z;
    const float THICK = 0.004;
    vec2 a = smoothstep(-uEdge.xy, uEdge.xy, vC) * (1.0 - smoothstep(vec2(1.0 + THICK, 1.0) - uEdge.xy, vec2(1.0 + THICK, 1.0) + uEdge.xy, vC));
    float body = a.x * a.y, d = clamp((vC.x - 1.0) / uEdge.z, 0.0, 1.0);
    float shade = uEdge.w * (1.0 - d) * (1.0 - d) * a.y * step(0.5, vC.x);
    mediump vec3 c = vec3(0.0);
    if (body > 0.0) {
        for (int i = 0; i < 4; i++) c += texture(uLabel, clamp(vC + vec2((float(i) - 1.5) * 0.25 * uSoft.x, 0.0), 0.0, 1.0)).rgb;
        c = mix(c * (0.25 * 1.08) + 0.004, vec3(0.62), smoothstep(1.0 - uEdge.x, 1.0 + uEdge.x, vC.x));       // the edge of the cardboard
        vec2 q = clamp(vC + uAt, 0.0, 1.0);
        c = film(light(texture(uStill, q).rgb, q, uCandleC * (texture(uFlick, vUv).r * 3.0)) * c);
    }
    o = vec4(c * body, body + (1.0 - body) * shade) * uSoft.y;
}
#else
void main() {
    mediump vec4 still = texture(uStill, vUv);
    mediump vec3 candle = uCandleC * (texture(uFlick, vUv).r * 3.0), c;
    if (still.a > 0.2) {
        mediump vec3 m0 = texture(uMask0, vUv).rgb, surf = vec3(1.0);
        vec3 h = uDisc * vec3(vUv, 1.0);
        vec2 q = h.xy / h.z - uRec.xy, t = vec2(uRot.x * q.x - uRot.y * q.y, uRot.y * q.x + uRot.x * q.y);   // turned with the record
        if (m0.g > 0.0) {
            vec2 l = t / uRec.w * vec2(0.5, -0.5) + 0.5;
            mediump vec3 art = texture(uLabel, l).rgb;
            if (uLabelMix < 1.0) art = mix(texture(uLabelOld, l).rgb, art, uLabelMix);
            surf = mix(surf, art * 1.05 + 0.004, m0.g);
        }
        // the turn shows on black vinyl as a faint uneven sheen, and the light breathes with the warp
        surf *= mix(1.0, texture(uSheen, t / uRec.z * 0.5 + 0.5).r * 0.4 + 0.8, m0.b);
        vec2 uv = vUv + vec2(0.0, 0.0012 * uRot.y * m0.b);
        c = light(texture(uStill, uv).rgb, uv, candle) * surf;
        // vinyl is blacker than its faint haze: keep the streaks of light, sink the rest
        c *= mix(1.0, 0.30 + 0.70 * smoothstep(0.02, 0.30, dot(c, vec3(0.2126, 0.7152, 0.0722)) * uFilm.x), m0.b);
    } else c = light(still.rgb, vUv, candle);

    o = vec4(film(c), 1.0);
}
#endif
