#version 300 es
// The weather on the window, as the light that gets through at each point of the plate. Soft: half the size of the screen is enough.
precision highp float;
precision mediump sampler2D;
in vec2 vUv;
uniform sampler2D uShadowS, uSky;                  // still shadows, patterns: rain, snow, leaves
uniform vec4 uOut;                                 // weather: 1 rain (uSky is rain.png), 2 snow, 3 wind; time; curve of the window image; strength
uniform mat3 uSkyWall, uSkyDeck;                   // plate uv -> the window pane, along the light
out mediump vec4 o;

// How much light the pane lets through at a point: water running down, flakes, branches
float pane(vec2 p) {
    float t = uOut.y;
    if (uOut.x < 1.5) {
        // two folds of water, one slower, pulled about by where it is thick; the drops stay on the glass
        float flow = texture(uSky, p * vec2(0.55, 0.22) + vec2(0.0, -t * 0.09)).b - 0.5;
        float a = texture(uSky, vec2(p.x * 0.85 + flow * 0.090, p.y * 0.50 - t * 0.030)).r - 0.5;
        mediump vec2 b = texture(uSky, vec2(p.x * 1.15 - flow * 0.012 + 0.31, p.y * 1.15)).rg - 0.5;
        return 1.0 + uOut.w * (a * (2.1 + 2.2 * flow) + b.y * 0.60 + b.x * 0.45);
    }
    if (uOut.x < 2.5) {
        float a = texture(uSky, p * 0.95 + vec2(sin(t * 0.31) * 0.05, -t * 0.050)).g, b = texture(uSky, p * 1.6 + vec2(0.4 + sin(t * 0.23 + 1.0) * 0.06, -t * 0.085)).g;
        return 1.0 - uOut.w * 0.80 * max(a, b * 0.8);
    }
    vec2 s = vec2(sin(t * 0.9) + 0.6 * sin(t * 1.7 + 1.0), 0.5 * sin(t * 1.3 + 0.5)) * 0.030 * (0.6 + 0.4 * sin(t * 0.21));
    float a = texture(uSky, p * 0.50 + s).b, b = texture(uSky, p * 0.83 + vec2(0.3, 0.6) - s * 1.6).b;
    return mix(1.0, smoothstep(0.30, 0.72, a) * (0.45 + 0.55 * smoothstep(0.25, 0.65, b)), uOut.w);
}

void main() {
    mediump vec4 s = texture(uShadowS, vUv);       // x: how upright the surface is, w: shadow of the arm
    vec3 a = uSkyWall * vec3(vUv, 1.0), b = uSkyDeck * vec3(vUv, 1.0);
    float l = max(mix(1.0, pane(mix(b.xy / b.z, a.xy / a.z, s.x)), 0.45 + 0.55 * s.x), 0.0) * s.w;       // softer on what lies flat: there the light comes in at a slant
    o = vec4(l * 0.25);
}
