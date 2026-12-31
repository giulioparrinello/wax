#version 300 es
// The arm, lit by what surrounds it: reflections baked per light and mixed with the same weights as the room.
precision highp float;
precision mediump sampler2D;
precision mediump sampler3D;
in vec3 vV;
in mediump vec3 vN;
in vec3 vUvH;
flat in mediump vec4 vF;
flat in mediump vec3 vA;
uniform sampler2D uEnv;          // three roughness levels and the diffuse one, stacked
uniform sampler2D uMask0;
uniform sampler3D uLut;
uniform mediump float uEk, uSeen;    // uSeen: 1 the arm, 0 its reflection
uniform mediump vec3 uFilm;
uniform mediump vec2 uVig;
out mediump vec4 o;

mediump vec3 dec(mediump vec3 e) { mediump vec3 y = min(e * e, 0.992); return uEk * y / (1.0 - y); }
/** Where a direction is in the folded image. */
vec2 fold(vec3 d) {
    d /= abs(d.x) + abs(d.y) + abs(d.z);
    vec2 e = d.z < 0.0 ? (1.0 - abs(d.yx)) * vec2(d.x < 0.0 ? -1.0 : 1.0, d.y < 0.0 ? -1.0 : 1.0) : d.xy;
    return (e * 0.5 + 0.5) * vec2(63.0 / 64.0, 63.0 / 256.0) + vec2(0.5 / 64.0, 0.5 / 256.0);
}
mediump vec3 film(mediump vec3 c) {
    vec3 p = clamp((log2(max(c * uFilm.x, 1e-4)) + 12.47393) / 16.5, 0.0, 1.0);
    return texture(uLut, p * (31.0 / 32.0) + 0.5 / 32.0).rgb;
}

void main() {
    mediump float k = uSeen > 0.5 ? 1.0 : texture(uMask0, vUvH.xy).b;
    if (k < 0.004) { o = vec4(0.0); return; }
    mediump vec3 v = normalize(vV), n = normalize(vN);
    if (dot(n, v) < 0.0) n = -n;
    vec2 r = fold(reflect(-v, n));
    mediump float g = 1.0 - max(dot(n, v), 0.0), g2 = g * g;
    mediump vec3 f = vF.rgb + (max(vec3(0.75), vF.rgb) - vF.rgb) * (g2 * g2 * g);
    mediump vec3 c = mix(dec(texture(uEnv, r).rgb), dec(texture(uEnv, r + vec2(0.0, 0.25)).rgb), vF.a) * f;
    if (vA.r > 0.0) c += dec(texture(uEnv, fold(n) + vec2(0.0, 0.75)).rgb) * vA;
    c = film(c);
    if (uSeen < 0.5) {
        // seen in the vinyl: faint, and lost with height because the grooves scatter it
        k *= exp(-vUvH.z * 26.0);
        mediump float z = 1.0 - max(v.z, 0.0);
        z *= z;
        o = vec4(c * ((0.05 + 0.55 * z * z) * k * 1.3 * uVig.y), 0.55 * k);
    } else o = vec4(max(c * uFilm.y - uFilm.z, 0.0) * uVig.y, 1.0);
}
