#version 300 es
// A candle that has burnt down, drawn over the still light where it stood: what is behind it, then the wax.
// The wax is baked at a few heights. In between, the two nearest are brought to the same height and mixed: the rim moves whole, the body stretches.
precision highp float;
precision mediump sampler2D;
in vec2 vUv;                                               // on the plate
uniform sampler2D uBase, uWaxA, uWaxB, uMove, uMoveB, uAddA, uAddB, uRatioA, uRatioB, uShadow;
uniform vec4 uStood, uBaseT, uWaxT;                        // that part of the plate; a tile in each image, and the step to the next
uniform vec3 uTop, uTopA, uTopB;                           // centre and radius of the rim now, and at the two heights
uniform vec3 uFoot;                                        // where it stands, and how far up the rim begins
uniform vec2 uBurn;
uniform mediump vec4 uK;
uniform mediump float uKc, uSk;
uniform mediump vec3 uLampC, uWindowC, uWashC, uSpotC, uPlinth, uWallC, uWax, uDesk, uMetal;
layout(location = 0) out mediump vec4 oLight;              // alpha: how much it covers the image below
layout(location = 1) out mediump vec4 oCandle;
#ifdef SKY
layout(location = 2) out mediump vec4 oWindow;
#endif
const float ASPECT = 16.0 / 9.0;

mediump vec3 dec(mediump vec3 e, mediump float k) { mediump vec3 y = min(e * e, 0.992); return k * y / (1.0 - y); }
mediump vec3 enc(mediump vec3 x, mediump float k) { return sqrt(x / (x + k)); }
mediump vec3 base(vec2 t, float x, float y) { return texture(uBase, t * uBaseT.xy + uBaseT.zw * vec2(x, y)).rgb; }

/** The same point of the candle when its rim was at another height. */
vec2 from(vec2 p, vec3 top, float g) {
    vec2 q = mix(p, top.xy + (p - uTop.xy) * (top.z / uTop.z), g);
    return clamp((q / vec2(ASPECT, 1.0) - uStood.xy) / uStood.zw, 0.004, 0.996);
}

void main() {
    vec2 t = clamp((vUv - uStood.xy) / uStood.zw, 0.004, 0.996), p = vUv * vec2(ASPECT, 1.0), up = uTop.xy - uFoot.xy, d = p - uFoot.xy;
    float g = uFoot.z > 0.05 ? clamp(dot(d, up) / dot(up, up) / uFoot.z, 0.0, 1.0) : 1.0;
    g *= 1.0 - smoothstep(1.10, 1.35, abs(d.x * up.y - d.y * up.x) / (length(up) * uTop.z));       // the wax in the dish stays where it is
    vec2 a = from(p, uTopA, g) * uWaxT.xy, b = from(p, uTopB, g) * uWaxT.xy;
    mediump float f = uBurn.y, alpha = clamp(mix(texture(uWaxA, a + uWaxT.zw * vec2(2.0, 1.0)).r, texture(uWaxB, b + uWaxT.zw * vec2(2.0, 1.0)).r, f), 0.0, 1.0);
    mediump vec3 mb = base(t, 2.0, 1.0), ma = base(t, 1.0, 1.0);
    mediump float free = mb.b;                              // what stands in front of the candle does not move with it
    alpha *= free;
    mediump float over = smoothstep(0.0, 0.06, max(mb.g, alpha));
    if (over < 0.004) discard;
    mediump vec3 tint = mix(vec3(1.0), uPlinth, ma.r) * mix(vec3(1.0), uWallC, ma.g) * mix(vec3(1.0), uDesk, ma.b) * mix(vec3(1.0), uMetal, mb.r) * (1.0 - alpha);
    mediump vec4 r = mix(texture(uRatioA, vUv), texture(uRatioB, vUv), f), s = texture(uShadow, vUv);
    r *= r * 5.0;
#define WAX(x, y, k) (mix(dec(texture(uWaxA, a + uWaxT.zw * vec2(x, y)).rgb, k), dec(texture(uWaxB, b + uWaxT.zw * vec2(x, y)).rgb, k), f) * uWax * free)
    mediump vec3 w = dec(base(t, 2.0, 0.0), uK.y) * r.y * tint + WAX(2.0, 0.0, uK.y);
    mediump vec3 l = w * uWindowC * s.w;
    if (uLampC.g > 0.0) l += (dec(base(t, 1.0, 0.0), uK.x) * r.x * tint + WAX(1.0, 0.0, uK.x)) * uLampC * s.y;
    if (uWashC.r + uWashC.g + uWashC.b > 0.0) l += (dec(base(t, 3.0, 0.0), uK.z) * r.z * tint + WAX(0.0, 1.0, uK.z)) * uWashC;
    if (uSpotC.g > 0.0) l += (dec(base(t, 0.0, 1.0), uK.w) * r.w * tint + WAX(1.0, 1.0, uK.w)) * uSpotC * s.z;
    // the flicker that comes later is the one of the room behind: here the wax must not follow it
    mediump float room = max(dot(mix(texture(uMove, vUv).rgb, texture(uMoveB, vUv).rgb, f), vec3(1.0)), 0.03);
    mediump vec3 c = (dec(base(t, 0.0, 0.0), uKc) + mix(dec(texture(uAddA, vUv).rgb, uKc), dec(texture(uAddB, vUv).rgb, uKc), f)) * tint + WAX(0.0, 0.0, uKc) / room;
    oLight = vec4(enc(l, uSk), over);
    oCandle = vec4(enc(c, uKc), over);
#ifdef SKY
    oWindow = vec4(enc(w, uK.y), over);
#endif
}
