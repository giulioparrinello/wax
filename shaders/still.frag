#version 300 es
// Sum of the lights that do not flicker, and the candle on coloured surfaces. Redrawn only when something changes, and only where it does.
precision highp float;
precision mediump sampler2D;
in vec2 vUv;
uniform sampler2D uLamp, uWindow, uWash, uSpot, uCandle, uMask0, uMask1, uMask2, uShadow, uCover, uText;
uniform sampler2D uAddA, uAddB, uRatioA, uRatioB;           // a candle burning down: light it brings, change of the other lights, at the heights above and below
uniform mediump vec2 uBurn;                                // is it burning down, how far from the first height to the second
uniform mediump vec4 uK;                                   // curve of each image
uniform mediump float uKc, uHasCover, uTextOn, uSk;
uniform mediump vec3 uLampC, uWindowC, uWashC, uSpotC;     // colour and intensity
uniform mediump vec3 uPlinth, uWallC, uWax, uDesk, uMetal;
uniform mat3 uCoverM, uTextM, uDisc;                       // plate uv -> cover, text and record coordinates
uniform vec2 uSpindle;
uniform vec4 uGaps[4];                                     // radii of the silences between songs
#ifdef PAPER
uniform mat3 uPlace;                                       // for the sleeve that is arriving: only the light on it, over the whole image
#endif
layout(location = 0) out mediump vec4 oLight;              // alpha: here is the record
layout(location = 1) out mediump vec4 oCandle;
#ifdef SKY
layout(location = 2) out mediump vec4 oWindow;
#endif

mediump vec3 dec(mediump vec3 e, mediump float k) { mediump vec3 y = min(e * e, 0.992); return k * y / (1.0 - y); }
mediump vec3 enc(mediump vec3 x, mediump float k) { return sqrt(x / (x + k)); }

void main() {
#ifdef PAPER
    vec3 at = uPlace * vec3(vUv * 0.976 + 0.012, 1.0);
    vec2 uv = at.xy / at.z;
#else
    vec2 uv = vUv;
#endif
    mediump vec3 m0 = texture(uMask0, uv).rgb, m1 = texture(uMask1, uv).rgb, m2 = texture(uMask2, uv).rgb;
    mediump vec3 t = vec3(1.0);
#ifndef PAPER
    if (uHasCover > 0.5 && m0.r > 0.0) {
        vec3 h = uCoverM * vec3(uv, 1.0);
        t *= mix(vec3(1.0), texture(uCover, clamp(h.xy / h.z, 0.0, 1.0)).rgb * 1.08 + 0.004, m0.r);
    }
#endif
    mediump vec3 wall = uWallC;
    if (uTextOn > 0.0 && m1.g > 0.0) {
        vec3 h = uTextM * vec3(uv, 1.0);
        vec2 c = h.xy / h.z;
        if (c.x > 0.0 && c.x < 1.0 && c.y > 0.0 && c.y < 1.0) wall *= 1.0 + uTextOn * 1.5 * texture(uText, c).r;
    }
    if (m0.b > 0.0) {
        vec3 h = uDisc * vec3(uv, 1.0);
        float r = length(h.xy / h.z - uSpindle), g = 0.0;
        for (int i = 0; i < 4; i++) {
            vec4 d = abs(vec4(r) - uGaps[i]) / 0.00065;
            g += dot(max(1.0 - d * d, 0.0), vec4(1.0));
        }
        t *= 1.0 + 0.9 * min(g, 1.0) * m0.b;
    }
    t *= mix(vec3(1.0), wall, m1.g) * mix(vec3(1.0), uPlinth, m1.r) * mix(vec3(1.0), uWax, m1.b)
       * mix(vec3(1.0), uDesk, m2.r) * mix(vec3(1.0), uMetal, m2.g);
    mediump vec4 s = texture(uShadow, uv), r = vec4(1.0);
    mediump vec3 c = dec(texture(uCandle, uv).rgb, uKc);
    if (uBurn.x > 0.5) {
        r = mix(texture(uRatioA, uv), texture(uRatioB, uv), uBurn.y);
        r *= r * 5.0;                                        // lamp, window, wash, spot
        c += mix(dec(texture(uAddA, uv).rgb, uKc), dec(texture(uAddB, uv).rgb, uKc), uBurn.y);
    }
    mediump vec3 w = vec3(0.0);                              // lights that are off cost nothing
#ifndef SKY
    if (uWindowC.r + uWindowC.g + uWindowC.b > 0.0)
#endif
        w = dec(texture(uWindow, uv).rgb, uK.y) * r.y;
    mediump vec3 l = w * uWindowC * s.w;
    if (uLampC.g > 0.0) l += dec(texture(uLamp, uv).rgb, uK.x) * uLampC * (s.y * r.x);
    if (uWashC.r + uWashC.g + uWashC.b > 0.0) l += dec(texture(uWash, uv).rgb, uK.z) * uWashC * r.z;
    if (uSpotC.g > 0.0) l += dec(texture(uSpot, uv).rgb, uK.w) * uSpotC * (s.z * r.w);
    oLight = vec4(enc(l * t, uSk), step(0.003, m0.g + m0.b));
    oCandle = vec4(enc(c * t, uKc), 1.0);
#ifdef SKY
    oWindow = vec4(enc(w * t, uK.y), 1.0);
#endif
}
