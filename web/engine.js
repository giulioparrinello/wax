// The room, drawn from baked lights. The Android version (Engine.java) follows the same steps with the same shaders.
const WALL_Y = 0.36, EK = 0.5, SK = 0.5, GAIN = 0.20;
const LAMPS = ['lamp', 'window', 'wash', 'spot'], PROBES = ['candleA', 'candleB', 'candleC', ...LAMPS];
// name: [vertex, fragment, define]. With weather the light of the window is drawn every frame
const SHADERS = { film: ['quad', 'film'], shadow: ['quad', 'shadow'], flick: ['quad', 'shadow', 'CANDLE'], still: ['quad', 'still'], stillSky: ['quad', 'still', 'SKY'], compose: ['quad', 'compose'], weather: ['quad', 'compose', 'SKY'], pane: ['quad', 'pane'],
  paper: ['quad', 'still', 'SKY', 'PAPER'], sleeve: ['sleeve', 'compose', 'SLEEVE'], sleeveSky: ['sleeve', 'compose', 'SKY', 'SLEEVE'], burn: ['quad', 'burn'], burnSky: ['quad', 'burn', 'SKY'],
  env: ['quad', 'env'], arm: ['arm', 'arm'], flame: ['flame', 'flame'], glow: ['flame', 'glow'] };
const CAP_R = [0.0046, 0.0085, 0.0165], ZOOM = 0.9375, ASPECT = 16 / 9;
const SLIDE = 1.7, FAR = 1.25;                         // seconds a new sleeve takes to arrive, and from how many sleeves away

// ---------- small maths, column-major ----------
const inv3 = m => {
  const [a, b, c, d, e, f, g, h, i] = m, A = e * i - f * h, B = f * g - d * i, C = d * h - e * g, D = 1 / (a * A + b * B + c * C);
  return [A * D, (c * h - b * i) * D, (b * f - c * e) * D, B * D, (a * i - c * g) * D, (c * d - a * f) * D, C * D, (b * g - a * h) * D, (a * e - b * d) * D];
};
/** Matrix from plate uv to the coordinates (s, t) of the plane O + s*U + t*V. */
function planeFromUv(vp, O, U, V) {
  const col = (p, w) => {
    const x = vp[0] * p[0] + vp[4] * p[1] + vp[8] * p[2] + vp[12] * w, y = vp[1] * p[0] + vp[5] * p[1] + vp[9] * p[2] + vp[13] * w,
      q = vp[3] * p[0] + vp[7] * p[1] + vp[11] * p[2] + vp[15] * w;
    return [0.5 * x + 0.5 * q, -0.5 * y + 0.5 * q, q];
  };
  return inv3([...col(U, 0), ...col(V, 0), ...col(O, 1)]);
}
const project = (vp, p) => {
  const w = vp[3] * p[0] + vp[7] * p[1] + vp[11] * p[2] + vp[15];
  return [0.5 + 0.5 * (vp[0] * p[0] + vp[4] * p[1] + vp[8] * p[2] + vp[12]) / w, 0.5 - 0.5 * (vp[1] * p[0] + vp[5] * p[1] + vp[9] * p[2] + vp[13]) / w];
};
const clamp = (x, a, b) => Math.min(b, Math.max(a, x)), mix = (a, b, t) => a + (b - a) * t, smooth = (a, b, x) => { const t = clamp((x - a) / (b - a), 0, 1); return t * t * (3 - 2 * t); };
const ease = (x, to, dt, tau) => to + (x - to) * Math.exp(-dt / tau);

const mul3 = (a, b) => { const o = []; for (let c = 0; c < 3; c++) for (let r = 0; r < 3; r++) o.push(a[r] * b[c * 3] + a[3 + r] * b[c * 3 + 1] + a[6 + r] * b[c * 3 + 2]); return o; };

// ---------- weather outside: which pattern is on the pane, how much light, how restless the air ----------
const WEATHER = { clear: { type: 0, light: 1, air: 1 }, rain: { type: 1, light: 0.75, air: 1.1, cold: 0.7 }, storm: { type: 1, light: 0.5, air: 1.5, cold: 0.85, bolts: true }, wind: { type: 3, light: 1, air: 2.1, cold: 0 }, snow: { type: 2, light: 0.95, air: 0.9, cold: 0.6 } };

export class Engine {
  constructor(canvas, options, base) {
    this.o = options; this.base = base; this.cfg = { ...options.defaults };
    const gl = this.gl = canvas.getContext('webgl2', { antialias: true, alpha: false });
    if (!gl) throw new Error('WebGL2 missing');
    this.canvas = canvas; this.time = 0; this.angle = 0; this.spin = 0; this.dirty = true; this.fade = 0; this.hasCover = 0; this.slide = null; this.burn = null; this.leave = false; this.after = null; this.out = false; this.dim = this.dimTo = 1;
    this.lit = {}; for (const k of ['candle', ...LAMPS]) this.lit[k] = 0;
    this.wash = [1, 0.5, 0.2]; this.albumColor = [1, 0.5, 0.2];
    this.flame = { x: 0, y: 0, h: 0.4, vx: 0, vy: 0, gust: 0, b: 1, smoke: 0 };
    this.arm = { deg: 272, lift: 0, state: 'rest' };
    this.track = { playing: false, frac: 0, bands: null, index: 0 };
    this.sky = { type: 0, w: 0, air: 1, light: 1, cold: 0 }; this.bolt = { next: 6, at: -9, power: 0 };
  }

  async init() {
    const gl = this.gl, get = async f => (await fetch('../shaders/' + f)).text();
    this.p = {};
    await Promise.all(Object.entries(SHADERS).map(async ([n, [v, f, ...defs]]) => { this.p[n] = this.program(await get(v + '.vert'), defs.reduce((s, d) => s.replace('\n', `\n#define ${d}\n`), await get(f + '.frag')), n); }));
    this.empty = gl.createVertexArray();
    const b = await (await fetch(this.base + 'arm.bin')).arrayBuffer(), [nv, ni] = new Uint32Array(b, 0, 2);
    this.armVao = gl.createVertexArray(); gl.bindVertexArray(this.armVao);
    gl.bindBuffer(gl.ARRAY_BUFFER, gl.createBuffer()); gl.bufferData(gl.ARRAY_BUFFER, new Uint8Array(b, 8, nv * 28), gl.STATIC_DRAW);
    [[0, 3, 0], [1, 3, 12], [2, 1, 24]].forEach(([i, n, off]) => { gl.enableVertexAttribArray(i); gl.vertexAttribPointer(i, n, gl.FLOAT, false, 28, off); });
    gl.bindBuffer(gl.ELEMENT_ARRAY_BUFFER, gl.createBuffer()); gl.bufferData(gl.ELEMENT_ARRAY_BUFFER, new Uint8Array(b, 8 + nv * 28, ni * 2), gl.STATIC_DRAW);
    this.armCount = ni; gl.bindVertexArray(null);
    this.white = this.texture(1, 1, new Uint8Array([255, 255, 255, 255]));
    this.cover = this.white; this.paper = this.target(192, 192, [gl.RGB10_A2, gl.RGB10_A2, gl.RGB10_A2]);
    this.black = this.texture(1, 1, new Uint8Array([0, 0, 0, 255])); this.same = this.texture(1, 1, new Uint8Array([114, 114, 114, 114]));      // no light to add, no change of the others
    this.text = this.texture(1, 1, new Uint8Array([0, 0, 0, 255]));
    const pattern = async n => this.texture(0, 0, await createImageBitmap(await (await fetch(n)).blob(), { colorSpaceConversion: 'none', premultiplyAlpha: 'none' }), { mip: true, repeat: true });
    this.skyTex = await pattern('sky.png'); this.rainTex = await pattern('rain.png');
    this.gl.texParameteri(this.gl.TEXTURE_2D, this.gl.TEXTURE_WRAP_T, this.gl.REPEAT);
    this.env = this.target(64, 256, [gl.RGB10_A2]);
    // the film response, a cube of colours; the sheen of the turning vinyl; the grain
    this.lut = gl.createTexture(); gl.bindTexture(gl.TEXTURE_3D, this.lut); gl.texStorage3D(gl.TEXTURE_3D, 1, gl.RGB10_A2, 32, 32, 32);
    for (const [k, x] of [['MIN_FILTER', 'LINEAR'], ['MAG_FILTER', 'LINEAR'], ['WRAP_S', 'CLAMP_TO_EDGE'], ['WRAP_T', 'CLAMP_TO_EDGE'], ['WRAP_R', 'CLAMP_TO_EDGE']]) gl.texParameteri(gl.TEXTURE_3D, gl['TEXTURE_' + k], gl[x]);
    this.lutF = gl.createFramebuffer();
    const N = 128, grey = f => { const d = new Uint8Array(N * N * 4); for (let i = 0; i < N * N; i++) d.fill(Math.round(f(i % N, i / N | 0) * 255), i * 4, i * 4 + 4); return d; };
    this.sheen = this.texture(N, N, grey((x, y) => { const q = (x + 0.5) / N * 2 - 1, w = (y + 0.5) / N * 2 - 1, a = Math.atan2(w, q), r = Math.hypot(q, w) * 0.1505; return (0.2 + 0.10 * Math.sin(a + r * 9) + 0.05 * Math.sin(a * 3 - r * 60) + 0.035 * Math.sin(a * 7 + r * 140)) / 0.4; }));
    this.noise = this.texture(N, N, grey(() => (Math.random() + Math.random()) / 2), { repeat: true });
    for (const [k, x] of [['MIN_FILTER', 'NEAREST'], ['MAG_FILTER', 'NEAREST'], ['WRAP_T', 'REPEAT']]) gl.texParameteri(gl.TEXTURE_2D, gl['TEXTURE_' + k], gl[x]);
    await this.setView(this.cfg.view);
  }

  program(vs, fs, name) {
    const gl = this.gl, p = gl.createProgram();
    for (const [t, s] of [[gl.VERTEX_SHADER, vs], [gl.FRAGMENT_SHADER, fs]]) {
      const h = gl.createShader(t); gl.shaderSource(h, s); gl.compileShader(h);
      if (!gl.getShaderParameter(h, gl.COMPILE_STATUS)) throw new Error(name + ': ' + gl.getShaderInfoLog(h));
      gl.attachShader(p, h);
    }
    gl.linkProgram(p);
    if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw new Error(name + ': ' + gl.getProgramInfoLog(p));
    const u = {}, n = gl.getProgramParameter(p, gl.ACTIVE_UNIFORMS);
    for (let i = 0; i < n; i++) { const a = gl.getActiveUniform(p, i), k = a.name.replace('[0]', ''); u[k] = { at: gl.getUniformLocation(p, a.name), type: a.type }; }
    return { p, u };
  }

  /** Sets uniforms by name; textures get a unit each. */
  use(name, vals) {
    const gl = this.gl, { p, u } = this.p[name]; gl.useProgram(p); let unit = 0;
    for (const [k, v] of Object.entries(vals)) {
      const e = u[k]; if (!e) continue;
      switch (e.type) {
        case gl.SAMPLER_2D: {
          const ts = Array.isArray(v) ? v : [v], us = ts.map(t => { gl.activeTexture(gl.TEXTURE0 + unit); gl.bindTexture(gl.TEXTURE_2D, t); return unit++; });
          gl.uniform1iv(e.at, us); break;
        }
        case gl.SAMPLER_3D: gl.activeTexture(gl.TEXTURE0 + unit); gl.bindTexture(gl.TEXTURE_3D, v); gl.uniform1i(e.at, unit++); break;
        case gl.FLOAT: gl.uniform1fv(e.at, Array.isArray(v) ? v : [v]); break;
        case gl.FLOAT_VEC2: gl.uniform2fv(e.at, v); break;
        case gl.FLOAT_VEC3: gl.uniform3fv(e.at, v); break;
        case gl.FLOAT_VEC4: gl.uniform4fv(e.at, v); break;
        case gl.FLOAT_MAT3: gl.uniformMatrix3fv(e.at, false, v); break;
        case gl.FLOAT_MAT4: gl.uniformMatrix4fv(e.at, false, v); break;
      }
    }
  }

  texture(w, h, data, { fmt, mip = false, repeat = false, srgb = false } = {}) {
    const gl = this.gl, t = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, t);
    if (fmt === 'e5') gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGB9_E5, w, h, 0, gl.RGB, gl.UNSIGNED_INT_5_9_9_9_REV, data);
    else if (data instanceof Uint8Array || data === null) gl.texImage2D(gl.TEXTURE_2D, 0, fmt || gl.RGBA8, w, h, 0, gl.RGBA, fmt === gl.RGB10_A2 ? gl.UNSIGNED_INT_2_10_10_10_REV : gl.UNSIGNED_BYTE, data);
    else gl.texImage2D(gl.TEXTURE_2D, 0, srgb ? gl.SRGB8_ALPHA8 : gl.RGBA8, gl.RGBA, gl.UNSIGNED_BYTE, data);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, mip ? gl.LINEAR_MIPMAP_LINEAR : gl.LINEAR); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, repeat ? gl.REPEAT : gl.CLAMP_TO_EDGE); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
    if (mip) gl.generateMipmap(gl.TEXTURE_2D);
    return t;
  }

  target(w, h, fmts) {
    const gl = this.gl, f = gl.createFramebuffer(), tex = fmts.map(x => this.texture(w, h, null, { fmt: x, repeat: false }));
    gl.bindFramebuffer(gl.FRAMEBUFFER, f);
    tex.forEach((t, i) => gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0 + i, gl.TEXTURE_2D, t, 0));
    gl.drawBuffers(tex.map((_, i) => gl.COLOR_ATTACHMENT0 + i));
    if (gl.checkFramebufferStatus(gl.FRAMEBUFFER) !== gl.FRAMEBUFFER_COMPLETE) throw new Error('framebuffer');
    gl.bindFramebuffer(gl.FRAMEBUFFER, null);
    return { f, tex, w, h };
  }

  /** Light: the big images are kept at 1280 instead of 2048, a third of the video memory. */
  async setView(name) {
    const gl = this.gl, turn = this.turn = (this.turn || 0) + 1, small = this.small = this.cfg.sharp === '720', dir = this.base + name + '/', v = await (await fetch(dir + 'view.json')).json();
    const img = async (f, big) => { const b = await createImageBitmap(await (await fetch(dir + f)).blob(), { colorSpaceConversion: 'none', premultiplyAlpha: 'none', ...(small && big ? { resizeWidth: 1280, resizeHeight: 720, resizeQuality: 'high' } : {}) }), t = this.texture(0, 0, b); b.close(); return t; };
    if (small) v.size = [1280, 720];
    const names = ['candle', 'candle-move', ...LAMPS, 'mask0', 'mask1', 'mask2'], tex = {};
    await Promise.all([...names.map(async n => { tex[n] = await img(n + '.webp', n !== 'candle-move'); }),
      ...PROBES.map(async n => { tex['p-' + n] = this.texture(128, 256, new Uint32Array(await (await fetch(`${dir}probe-${n}.bin`)).arrayBuffer()), { fmt: 'e5', repeat: true }); })]);
    if (turn !== this.turn) { Object.values(tex).forEach(t => gl.deleteTexture(t)); return; }           // meanwhile another one was chosen
    if (this.v) { Object.values(this.v.tex).forEach(t => gl.deleteTexture(t)); this.freeWax(); }
    const m = v.viewProj;
    if (!this.flick) { this.shadow = this.target(1024, 576, [gl.RGBA8]); this.flick = this.target(512, 288, [gl.RGB10_A2]); }
    v.tex = tex; v.name = name;
    v.disc = planeFromUv(m, [0, 0, v.spindle[2]], [1, 0, 0], [0, 1, 0]);
    v.deck = planeFromUv(m, [0, 0, v.deckZ], [1, 0, 0], [0, 1, 0]);
    v.wall = planeFromUv(m, [0, WALL_Y, 0], [1, 0, 0], [0, 0, 1]);
    if (v.cover) { const [a, b, , d] = v.cover, s = (p, q) => p.map((x, i) => x - q[i]); v.coverM = planeFromUv(m, a, s(b, a), s(d, a)); v.place = inv3(v.coverM); }
    v.textM = planeFromUv(m, [-0.185, WALL_Y, 0.400], [0.60, 0, 0], [0, 0, -0.225]);
    // the pane of the window, seen along the light: x to the side, y down
    const d0 = name === 'top' ? [0.55, 0.30, -0.62] : [0.66, 0.62, -0.42], dn = Math.hypot(...d0), d = v.sun = d0.map(x => x / dn), dh = Math.hypot(d[0], d[1]), a = [d[1] / dh, -d[0] / dh, 0];
    let b = [d[1] * a[2] - d[2] * a[1], d[2] * a[0] - d[0] * a[2], d[0] * a[1] - d[1] * a[0]]; if (b[2] > 0) b = b.map(x => -x);
    v.skyWall = mul3([a[0], b[0], 0, a[2], b[2], 0, a[1] * WALL_Y, b[1] * WALL_Y, 1], v.wall); v.skyDeck = mul3([a[0], b[0], 0, a[1], b[1], 0, a[2] * v.deckZ, b[2] * v.deckZ, 1], v.deck); if (name === 'top') v.skyWall = v.skyDeck;               // there the sleeve lies on the desk
    this.v = v; this.dirty = true; this.fade = 0; this.settle();
  }

  /** The first cover is there at once; the next ones slide in front of the last. Skipping songs in a hurry only shows the last one asked for. */
  setCover(img, colour) {
    const gl = this.gl, tex = this.texture(0, 0, img, { mip: true, srgb: true }), s = this.slide; this.albumColor = colour || [1, 0.5, 0.2];
    if (!this.hasCover || this.fade < 0.05) { this.settle(); if (this.hasCover) gl.deleteTexture(this.cover); this.cover = tex; this.hasCover = 1; this.dirty = true; }
    else if (s) { if (s.next) gl.deleteTexture(s.next); s.next = tex; }
    else this.slide = { tex, t: 0, left: 1 };
  }

  /** The sleeve on its way is in its place. */
  settle() {
    const s = this.slide; if (!s) return;
    if (!s.there) { this.gl.deleteTexture(this.cover); this.cover = s.tex; }
    if (s.next) { this.gl.deleteTexture(this.cover); this.cover = s.next; }
    this.slide = null; this.dirty = true;
  }

  stepSlide(dt) {
    const s = this.slide; if (!s) return;
    const x = s.x ?? -FAR; s.t = Math.min(1, s.t + dt / SLIDE * (s.next ? 2.5 : 1));
    s.x = -FAR * Math.pow(1 - s.t, 2.6); s.y = -0.030 * Math.pow(1 - s.t, 1.4); s.speed = s.x - x;                          // in fast, down gently
    if (s.t === 1) {
      if (!s.there) { this.gl.deleteTexture(this.cover); this.cover = s.tex; s.there = true; this.dirty = true; }          // now it is part of the room: the one on top fades away
      s.left -= dt / 0.25;
      if (s.left <= 0 || s.next) this.slide = s.next ? { tex: s.next, t: 0, left: 1 } : null;
    }
  }

  // ---------- the candle burning down ----------

  /** 0: a new candle, 1: burnt down. null: not a timer, the candle stays new. A shorter candle is replaced while the room is dark. */
  setBurn(x) {
    if (this.leave || (this.burn > 0.02 && (x === null || x < this.burn - 0.02))) { this.leave = true; this.after = x; } else this.show(x);
  }

  show(x) { if (x === null && this.burn !== null) { this.freeWax(); this.dirty = true; } this.burn = x; }

  freeWax() { const w = this.wax; this.wax = null; if (w) Object.values(w.tex).forEach(t => t !== this.black && t !== this.same && this.gl.deleteTexture(t)); }

  /** The images of the two heights around the one of now. The last ones stay until the new ones are here. */
  async loadWax(a) {
    if (this.loading === a) return; this.loading = a;
    const v = this.v, dir = this.base + v.name + '/burn-', gl = this.gl, old = this.wax, tex = {};
    const img = async f => { const b = await createImageBitmap(await (await fetch(dir + f + '.webp')).blob(), { colorSpaceConversion: 'none', premultiplyAlpha: 'none' }), t = this.texture(0, 0, b); b.close(); return t; };
    const one = async (k, f) => { tex[k] = old?.tex[k] && k === 'base' ? old.tex[k] : await f(); };
    await Promise.all([one('base', () => img('base')), ...[a, a + 1].flatMap((n, i) => [one('move' + i, () => img('move' + n)), one('wax' + i, () => img('wax' + n)),
      one('add' + i, async () => n ? await img('add' + n) : this.black), one('ratio' + i, async () => n ? await img('ratio' + n) : this.same),
      one('probe' + i, async () => this.texture(64, 128, new Uint32Array(await (await fetch(`${dir}probe${n}.bin`)).arrayBuffer()), { fmt: 'e5', repeat: true }))])]);
    if (this.v !== v || this.burn === null) { this.loading = -1; Object.values(tex).forEach(t => t !== this.black && t !== this.same && gl.deleteTexture(t)); if (this.v === v) this.wax = null; return; }
    if (old) for (const [k, t] of Object.entries(old.tex)) if (k !== 'base' && t !== this.black && t !== this.same) gl.deleteTexture(t);
    this.wax = { a, tex }; this.loading = -1; this.dirty = true;
  }

  /** Where the rim is, and how to bring the baked ones there. Null when the candle is new. */
  waxNow() {
    const v = this.v, B = v.burn; if (this.burn === null || !B) return null;
    const H = B.heights, h = mix(H[0], H[H.length - 1], this.burn); let a = 0; while (a < H.length - 2 && h < H[a + 1]) a++;
    if (!this.wax || this.wax.a !== a) { this.loadWax(a); if (!this.wax) return null; a = this.wax.a; }
    const m = v.viewProj, at = p => { const u = project(m, p); return [u[0] * ASPECT, u[1]]; }, n = Math.hypot(m[0], m[4], m[8]), side = [m[0] / n, m[4] / n, m[8] / n];
    const rim = z => { const c = at([...B.at, z]), e = at([B.at[0] + side[0] * B.radius, B.at[1] + side[1] * B.radius, z]); return [...c, Math.hypot(e[0] - c[0], e[1] - c[1])]; };
    const top = rim(h), foot = at([...B.at, 0]), up = [top[0] - foot[0], top[1] - foot[1]], len = up[0] ** 2 + up[1] ** 2; let low = 1;
    for (let i = 0; i < 16; i++) { const p = at([B.at[0] + Math.cos(i * Math.PI / 8) * B.radius, B.at[1] + Math.sin(i * Math.PI / 8) * B.radius, h - 0.004]); low = Math.min(low, ((p[0] - foot[0]) * up[0] + (p[1] - foot[1]) * up[1]) / len); }
    const f = clamp((H[a] - h) / (H[a] - H[a + 1]), 0, 1);
    return { h, f, flame: mix(B.flame[a], B.flame[a + 1], f), top, topA: rim(H[a]), topB: rim(H[a + 1]), foot: [...foot, low], tex: this.wax.tex };
  }

  setText(canvas) { this.gl.deleteTexture(this.text); this.text = this.texture(0, 0, canvas, { mip: true }); this.dirty = true; }

  setTrack(t) {
    if (t.id !== this.track.id && this.track.id !== undefined) { this.flame.gust = 1; this.cue = true; }
    if (JSON.stringify(t.bands) !== JSON.stringify(this.track.bands)) this.dirty = true;
    Object.assign(this.track, t);
  }

  /** The part of the plate where the arm can cast its shadow: from the arm to where each light throws it, on the turntable and on the wall. */
  shadowBox(capA, capB, lights) {
    const v = this.v, b = [1, 1, 0, 0], m = v.viewProj; let all = false;
    const add = (p, r) => {
      const w = m[3] * p[0] + m[7] * p[1] + m[11] * p[2] + m[15]; if (w < 0.05) { all = true; return; }
      const u = project(m, p), e = r * 3 / w; b[0] = Math.min(b[0], u[0] - e); b[1] = Math.min(b[1], u[1] - e * 1.78); b[2] = Math.max(b[2], u[0] + e); b[3] = Math.max(b[3], u[1] + e * 1.78);
    };
    capA.concat(capB).forEach((p, i) => {
      const r = CAP_R[i % 3]; add(p, r);
      for (const [x, y, z, size] of lights) {
        if (!size) continue;
        const L = [x, y, z], far = Math.hypot(p[0] - x, p[1] - y, p[2] - z), hit = k => { if (k <= 1) return; const q = p.map((c, j) => L[j] + (c - L[j]) * k); add(q, r + size * (k - 1) + 0.001); };
        if (z > p[2] + 0.004) hit((z - v.deckZ) / (z - p[2])); else all = true;
        if (p[1] > y + 0.004) { const k = (WALL_Y - y) / (p[1] - y), top = z + (p[2] - z) * k; if (top > v.deckZ) hit(k); }
      }
    });
    return all ? [-1, -1, 2, 2] : b;
  }

  /** Every film has its cube, drawn when it is chosen. */
  drawLut(film) {
    const gl = this.gl, k = film[1] + '/' + film[2]; if (this.lutKey === k) return; this.lutKey = k;
    gl.bindFramebuffer(gl.FRAMEBUFFER, this.lutF); gl.viewport(0, 0, 32, 32);
    for (let i = 0; i < 32; i++) { gl.framebufferTextureLayer(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, this.lut, 0, i); this.use('film', { uCrop: [1, 1, 0, 0], uFlip: -1, uLook: [i, film[1], film[2]] }); gl.drawArrays(gl.TRIANGLES, 0, 3); }
  }

  /** Radius of the groove for the song and the point it has reached. */
  grooveRadius() {
    const v = this.v, t = this.track, b = t.bands ? t.bands[t.index] : [0, 1];
    return mix(v.grooveOut, v.grooveIn, mix(b[0], b[1], clamp(t.frac, 0, 1)));
  }

  armFor(r) { const v = this.v, L = v.armLen, D = v.pivotDist; return 180 + v.pivotDeg + Math.acos((L * L + D * D - r * r) / (2 * L * D)) * 180 / Math.PI; }

  stepArm(dt) {
    const a = this.arm, play = this.track.playing, goal = play || this.track.id !== undefined ? this.armFor(this.grooveRadius()) : this.v.restDeg, d0 = a.deg, l0 = a.lift;
    const far = Math.abs(goal - a.deg) > 0.35 || this.cue, up = 3.6;
    // up, across, down: never drag the needle over the record
    if (!play) { a.lift = ease(a.lift, this.track.id === undefined && Math.abs(goal - a.deg) < 0.2 ? 0 : 1.6, dt, 0.28); if (a.lift > 1.2 || this.track.id === undefined) a.deg = ease(a.deg, goal, dt, 0.9); }
    else if (far) {
      if (a.lift < up * 0.8) a.lift = ease(a.lift, up, dt, 0.22);
      else { a.lift = ease(a.lift, up, dt, 0.3); a.deg += clamp((goal - a.deg) * 2.2, -26, 26) * dt; if (Math.abs(goal - a.deg) < 0.3) this.cue = false; }
    } else { a.deg = ease(a.deg, goal, dt, 0.5); a.lift = ease(a.lift, 0, dt, 0.42); if (a.lift < 0.004) a.lift = 0; }
    a.step = Math.abs(a.deg - d0) + Math.abs(a.lift - l0);
    a.down = play && a.lift < 0.25;
  }

  stepFlame(dt, amount) {
    const f = this.flame, t = this.time, n = (s, o) => Math.sin(t * s + o) * 0.5 + Math.sin(t * s * 1.73 + o * 2.1) * 0.3 + Math.sin(t * s * 3.1 + o * 0.7) * 0.2;
    f.gust *= Math.exp(-dt / 0.9);
    const breath = Math.max(0, Math.sin(t * 0.23 + 1.3) * Math.sin(t * 0.11) - 0.35) * 1.4, k = amount * this.sky.air * (0.30 + breath) + f.gust * 1.5;
    const tx = n(5.1, 0.3) * 0.75 * k + f.gust * 0.5, ty = n(4.3, 2.0) * 0.6 * k;
    f.vx += ((tx - f.x) * 90 - f.vx * 9) * dt; f.vy += ((ty - f.y) * 90 - f.vy * 9) * dt; f.x += f.vx * dt; f.y += f.vy * dt;
    f.h = clamp(0.42 + n(3.7, 4.0) * 0.45 * k - Math.hypot(f.x, f.y) * 0.3, 0, 1);
    f.b = clamp(1 + n(9.0, 1.0) * 0.10 * k + n(2.1, 3.0) * 0.07 * k - f.gust * 0.22, 0.4, 1.25);
    // weights of the three baked positions: left, right, back and higher
    const c = clamp(f.h * 0.8 + f.y * 0.3, 0, 1), a = (1 - c) * clamp(0.5 - f.x * 0.5, 0, 1);
    f.w = [a, 1 - c - a, c];
  }

  /** Changes of weather go through a moment of clear sky. Lightning is two strokes at most, far apart: gentle on the eyes. */
  stepSky(dt) {
    const s = this.sky, to = WEATHER[this.cfg.weather] || WEATHER.clear, b = this.bolt;
    if (s.type !== to.type) { s.w = Math.max(0, s.w - dt / 0.7); if (s.w === 0) { s.type = to.type; this.dirty = true; } } else s.w = Math.min(1, s.w + dt / 1.2);
    for (const k of ['air', 'light', 'cold']) s[k] = ease(s[k], to[k] || 0, dt, 0.8);
    let flash = 0;
    if (to.bolts) {
      if (this.time > b.next) {
        const far = Math.random(); b.at = this.time; b.power = 1 - far * 0.7; b.twice = Math.random() < 0.6; b.next = this.time + 9 + Math.random() * 24;
        this.onLightning?.(0.7 + far * 4.3, b.power);
      }
    } else b.next = this.time + 4;
    const f = t => t < 0 ? 0 : Math.min(1, t / 0.03) * (Math.exp(-t / 0.10) + 0.22 * Math.exp(-t / 0.40)), t = this.time - b.at;
    if (t < 3) flash = b.power * (f(t) + (b.twice ? 0.55 * f(t - 0.45) : 0));
    s.flash = flash;
  }

  colors() {
    const c = this.cfg, T = this.o.tints, win = c.windowColor === 'clock' ? this.clockLight() : T.windowColor[c.windowColor];
    const wash = c.washColor === 'album' ? this.albumColor : T.washColor[c.washColor];
    const lvl = k => Math.pow(c[k] / 7, 1.7), goal = { candle: this.out ? 0 : lvl('candle'), lamp: lvl('lamp') * 1.5, window: (c.weather === 'clear' ? lvl('window') * 1.5 : Math.max(0.8, lvl('window') * 1.5)) * this.sky.light, wash: lvl('wash') * 1.1, spot: lvl('spot') * 1.25 };
    return { goal, win, wash };
  }

  clockLight() {
    const T = this.o.tints.windowColor, d = new Date(), h = d.getHours() + d.getMinutes() / 60, keys = [[0, T.moon], [5.5, T.moon], [7, T.dawn], [9.5, T.day], [16, T.day], [18.5, T.sunset], [20.5, T.moon], [24, T.moon]];
    for (let i = 1; i < keys.length; i++) if (h <= keys[i][0]) { const [a, A] = keys[i - 1], [b, B] = keys[i], t = (h - a) / (b - a); return A.map((x, j) => mix(x, B[j], t)); }
    return T.moon;
  }

  frame(dt) {
    if (!this.v) return;
    const gl = this.gl, v = this.v, c = this.cfg, T = this.o.tints;
    dt = Math.min(dt, 0.1); this.time += dt; this.fade = clamp(this.fade + (this.leave ? -dt / 0.35 : dt / 0.9), 0, 1);
    if (this.leave && this.fade === 0) { this.leave = false; this.out = false; this.show(this.after); }
    this.dim = ease(this.dim, this.dimTo, dt, this.dimTo > this.dim ? 0.4 : 3);
    const { goal, win, wash } = this.colors();
    const wax = this.waxNow();
    if (wax && Math.abs(this.burn - (this.burnt ?? 9)) > 0.0008) { this.burnt = this.burn; this.dirty = true; }          // a tenth of a millimetre
    this.stepSlide(dt);
    let ch = this.dirty;
    for (const k in goal) { const n = ease(this.lit[k], goal[k], dt, k === 'candle' ? 0.25 : 0.5); if (Math.abs(n - goal[k]) > 0.002) { ch = ch || k !== 'candle'; this.lit[k] = n; } else if (this.lit[k] !== goal[k]) { this.lit[k] = goal[k]; ch = true; } }
    this.wash = this.wash.map((x, i) => { const n = ease(x, wash[i], dt, 0.9); if (Math.abs(n - wash[i]) > 0.003) ch = true; return n; });
    this.stepSky(dt); this.stepFlame(dt, c.flicker / 5); this.stepArm(dt);
    const rpm = { 33: 33.333, 45: 45, slow: 10 }[c.speed]; this.spin = ease(this.spin, this.track.playing ? rpm * 6 : 0, dt, this.track.playing ? 0.8 : 1.3); this.angle = (this.angle + this.spin * dt) % 360;

    // blown out: the wick smokes for a while
    const f = this.flame, lit = this.lit.candle > 0.02;
    if (this.wasLit && goal.candle === 0) f.smoke = 1; this.wasLit = goal.candle > 0; if (!lit) f.smoke *= Math.exp(-dt / 2.6);

    // the arm in space
    const A = this.arm, a = A.deg * Math.PI / 180, l = -A.lift * Math.PI / 180, ca = Math.cos(a), sa = Math.sin(a), cl = Math.cos(l), sl = Math.sin(l), P = v.pivot;
    const wob = A.down ? Math.sin(this.angle * Math.PI / 180) * 0.00022 : 0;
    const M = [ca * cl, sa * cl, -sl, 0, -sa, ca, 0, 0, ca * sl, sa * sl, cl, 0, P[0], P[1], P[2] + wob, 1];
    const at = (x, y, z) => [M[0] * x + M[4] * y + M[8] * z + M[12], M[1] * x + M[5] * y + M[9] * z + M[13], M[2] * x + M[6] * y + M[10] * z + M[14]];
    const capA = [at(-0.03, 0, 0), at(v.tip[0] - 0.033, 0.012, -0.007), at(-0.064, 0, 0)], capB = [at(v.armLen - 0.045, 0, 0), at(v.tip[0] - 0.004, 0.001, -0.009), at(-0.036, 0, 0)];
    const sky = this.sky, F = v.flames, w = f.w, fl = [0, 1, 2].map(i => F[0][i] * w[0] + F[1][i] * w[1] + F[2][i] * w[2]); fl[2] += 0.016 + (wax ? wax.h - v.burn.heights[0] : 0);
    const S = v.spindle, sun = S.map((x, i) => x - v.sun[i] * 3);
    const full = { uCrop: [1, 1, 0, 0], uFlip: -1 }, t = v.tex, k = v.k;
    gl.disable(gl.BLEND); gl.disable(gl.DEPTH_TEST); gl.bindVertexArray(this.empty);

    const pass = (tg, name, vals) => { gl.bindFramebuffer(gl.FRAMEBUFFER, tg.f); gl.viewport(0, 0, tg.w, tg.h); this.use(name, { ...full, ...vals }); gl.drawArrays(gl.TRIANGLES, 0, 3); };
    const film = this.o.film[c.film].slice(); film[0] *= 0.30 + c.brightness / 10 * 0.95; if (c.oled === 'on') film[3] = Math.max(film[3], 0.012);
    this.drawLut(film);
    const lights = [[...fl, 0.013], [...v.lamp, this.lit.lamp > 0 ? 0.075 : 0], [...v.spot, this.lit.spot > 0 ? 0.035 : 0], [...sun, this.lit.window > 0 ? 0.03 : 0]];         // size 0: off
    const shadow = (tg, name, ls, more) => pass(tg, name, { uMask0: t.mask0, uMask1: t.mask1, uDisc: v.disc, uDeck: v.deck, uWall: v.wall, uDiscZ: S[2], uDeckZ: v.deckZ, uWallY: WALL_Y,
      uCapA: capA.flat(), uCapB: capB.flat(), uCapR: CAP_R, uLight: lights.flat(), uBox: this.shadowBox(capA, capB, ls), ...more });
    const W4 = wax && { uStood: v.burn.box, uBaseT: v.burn.base, uWaxT: v.burn.wax, uBase: wax.tex.base };
    shadow(this.flick, 'flick', lights.slice(0, 1), { uMove: wax ? wax.tex.move0 : t['candle-move'], uMoveB: wax ? wax.tex.move1 : t['candle-move'], uBurn: wax ? wax.f : 0, uFlameW: w });
    this.moved = (this.moved || 0) + Math.abs(A.step); if (this.moved > 0.02) { ch = true; this.moved = 0; }

    const L = this.lit, col = (key, rgb) => rgb.map(x => x * L[key] * GAIN / k[key]);
    const wl = 0.2126 * win[0] + 0.7152 * win[1] + 0.0722 * win[2], cold = [0.62, 0.86, 1.18].map(x => x * wl), bolt = [0.80, 0.92, 1.15].map(x => x * sky.flash * 8 * GAIN / k.window);
    const C = { candle: col('candle', [1, 1, 1]), lamp: col('lamp', [1, 1, 1]), window: col('window', win.map((x, i) => mix(x, cold[i], sky.cold))).map((x, i) => x + bolt[i]), wash: col('wash', this.wash), spot: col('spot', [1, 1, 1]) };
    // the still light is as large as the screen needs; the window has a place of its own when there is weather
    const W = this.canvas.width, H = this.canvas.height, sw = Math.min(v.size[0], Math.ceil(W / ZOOM)), sh0 = Math.min(v.size[1], Math.ceil(H / ZOOM)), n = sky.type ? 3 : 2;
    if (!this.still || this.still.w !== sw || this.still.h !== sh0 || this.still.tex.length !== n) {
      if (this.still) { this.still.tex.forEach(x => gl.deleteTexture(x)); gl.deleteFramebuffer(this.still.f); }
      this.still = this.target(sw, sh0, Array(n).fill(gl.RGB10_A2)); ch = true;
    }
    if (ch) {
      shadow(this.shadow, 'shadow', lights.slice(1), W4 || { uBase: this.black, uStood: [0, 0, 0, 0] });
    }
    if (ch || this.slide) {
      const wallText = (c.text === 'wall' || c.clock === 'wall') && v.name === 'room' ? 1 : 0;
      const light = { uCandle: t.candle, uKc: k.candle, uDisc: v.disc, uSpindle: [S[0], S[1]], uGaps: this.gapRadii(), uLamp: t.lamp, uWindow: t.window, uWash: t.wash, uSpot: t.spot, uMask0: t.mask0, uMask1: t.mask1, uMask2: t.mask2, uShadow: this.shadow.tex[0], uCover: this.cover, uText: this.text,
        uBurn: [wax ? 1 : 0, wax ? wax.f : 0], uAddA: wax?.tex.add0 ?? this.black, uAddB: wax?.tex.add1 ?? this.black, uRatioA: wax?.tex.ratio0 ?? this.same, uRatioB: wax?.tex.ratio1 ?? this.same,
        uK: LAMPS.map(n => k[n]), uLampC: C.lamp, uWindowC: sky.type ? [0, 0, 0] : C.window, uWashC: C.wash, uSpotC: C.spot, uPlinth: T.plinth[c.plinth], uWallC: T.wall[c.wall], uWax: T.wax[c.wax], uDesk: T.desk[c.desk], uMetal: T.metal[c.metal],
        uCoverM: v.coverM || [0, 0, 0, 0, 0, 0, 0, 0, 1], uTextM: v.textM, uHasCover: v.cover ? this.hasCover : 0, uTextOn: wallText, uSk: SK };
      if (ch) {
        pass(this.still, sky.type ? 'stillSky' : 'still', light);
        if (wax) {
          const [x, y, bw, bh] = v.burn.box, s = this.still; gl.enable(gl.SCISSOR_TEST); gl.scissor(Math.floor(x * s.w), Math.floor(y * s.h), Math.ceil(bw * s.w), Math.ceil(bh * s.h));
          gl.enable(gl.BLEND); gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA); gl.colorMask(true, true, true, false);
          pass(s, sky.type ? 'burnSky' : 'burn', { ...light, ...W4, uWaxA: wax.tex.wax0, uWaxB: wax.tex.wax1, uMove: wax.tex.move0, uMoveB: wax.tex.move1, uTop: wax.top, uTopA: wax.topA, uTopB: wax.topB, uFoot: wax.foot });
          gl.colorMask(true, true, true, true); gl.disable(gl.BLEND); gl.disable(gl.SCISSOR_TEST);
        }
        this.dirty = false;
      }
      if (this.slide && v.place) pass(this.paper, 'paper', { ...light, uPlace: v.place });
    }
    const pc = [...(wax ? [1 - wax.f, wax.f, 0] : w).map(x => C.candle.map(y => y * x * f.b)), C.lamp, C.window, C.wash, C.spot];
    pass(this.env, 'env', { uP: PROBES.map((n, i) => wax && i < 2 ? wax.tex['probe' + i] : t['p-' + n]), uC: pc.flat(), uEk: EK });

    // the screen shows a little less than the plate: room to drift, against burn-in
    const z = ZOOM, sh = c.oled === 'on' ? this.drift() : [0, 0], crop = [z, z, (1 - z) / 2 * (1 + sh[0]), (1 - z) / 2 * (1 + sh[1])];
    if (sky.type) {
      const pw = Math.min(960, W >> 1), ph = Math.min(540, H >> 1);
      if (!this.pane || this.pane.w !== pw || this.pane.h !== ph) { if (this.pane) { gl.deleteTexture(this.pane.tex[0]); gl.deleteFramebuffer(this.pane.f); } this.pane = this.target(pw, ph, [gl.RGB10_A2]); }
      pass(this.pane, 'pane', { uOut: [sky.type, this.time, 0, sky.w], uShadowS: this.shadow.tex[0], uSky: sky.type === 1 ? this.rainTex : this.skyTex, uSkyWall: v.skyWall, uSkyDeck: v.skyDeck });
    }
    gl.bindFramebuffer(gl.FRAMEBUFFER, null); gl.viewport(0, 0, W, H); gl.clear(gl.DEPTH_BUFFER_BIT);
    const vig = [{ dark: 0, top: 0.38 }[v.name] ?? 0.55, this.fade * this.dim], ra = this.angle * Math.PI / 180, look = [film[0], 1 / (1 - film[3]), film[3] / (1 - film[3])];
    const sv = this.slide, room = { uCrop: crop, uFlip: 1, uStill: this.still.tex[0], uCandle: this.still.tex[1], uFlick: this.flick.tex[0], uMask0: t.mask0, uLabel: sv?.tex ?? this.cover, uLabelOld: this.cover, uSheen: this.sheen, uNoise: this.noise, uLut: this.lut,
      uKc: k.candle, uSk: SK, uLabelMix: sv ? smooth(0.15, 0.7, sv.t) : 1, uCandleC: C.candle.map(x => x * f.b), uDisc: v.disc, uRec: [S[0], S[1], v.recordR, v.labelR], uRot: [Math.cos(ra), Math.sin(ra)], uFilm: look, uVig: vig, uSeed: [Math.random(), Math.random()].map(x => Math.floor(x * 128) / 128),
      uOut: [sky.type, this.time, k.window, sky.w], uWindow: this.still.tex[2], uPane: this.pane?.tex[0], uWindowC: C.window };
    this.use(sky.type ? 'weather' : 'compose', room); gl.drawArrays(gl.TRIANGLES, 0, 3);
    if (sv && v.place) {
      const px = 1 / (Math.hypot(...[0, 1].map(i => v.place[i] / v.place[8])) * W), run = Math.min(0.12, Math.abs(sv.speed || 0)) * 0.5, near = 1 - Math.pow(1 - sv.t, 1.4);
      gl.enable(gl.BLEND); gl.blendFunc(gl.ONE, gl.ONE_MINUS_SRC_ALPHA);
      this.use(sky.type ? 'sleeveSky' : 'sleeve', { ...room, uStill: this.paper.tex[0], uCandle: this.paper.tex[1], uWindow: this.paper.tex[2], uPlace: v.place, uAt: [sv.x, sv.y],
        uEdge: [px + run * 0.5, px, mix(0.16, 0.03, near), 0.55], uSoft: [run, clamp(sv.left, 0, 1)] });
      gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4); gl.disable(gl.BLEND);
    }

    // arm: first its reflection in the vinyl, then itself
    const arm = { uModel: M, uViewProj: v.viewProj, uCrop: crop, uEnv: this.env.tex[0], uMask0: t.mask0, uEye: v.eye, uMetal: T.metal[c.metal], uEk: EK, uFilm: look, uVig: vig, uLut: this.lut };
    gl.bindVertexArray(this.armVao); gl.enable(gl.DEPTH_TEST);
    // the reflection is see-through: depth first, so that each point is drawn once
    const draw = () => gl.drawElements(gl.TRIANGLES, this.armCount, gl.UNSIGNED_SHORT, 0);
    this.use('arm', { ...arm, uMirror: [1, S[2]], uSeen: 0 }); gl.colorMask(false, false, false, false); draw(); gl.colorMask(true, true, true, true);
    gl.enable(gl.BLEND); gl.blendFunc(gl.ONE, gl.ONE_MINUS_SRC_ALPHA); gl.depthFunc(gl.EQUAL); draw(); gl.depthFunc(gl.LESS);
    gl.disable(gl.BLEND); gl.clear(gl.DEPTH_BUFFER_BIT);
    this.use('arm', { ...arm, uMirror: [0, S[2]], uSeen: 1 }); draw();
    gl.disable(gl.DEPTH_TEST);

    const asp = W / H, scr = p => { const u = project(v.viewProj, p); return [(u[0] - crop[2]) / crop[0] * asp, (u[1] - crop[3]) / crop[1]]; };
    if (L.lamp > 0.02 && v.lamp[2] < 0.3) {
      const a = scr([v.lamp[0], v.lamp[1], v.lamp[2] - 0.0778]), b = scr([v.lamp[0], v.lamp[1], v.lamp[2] + 0.0778]), g = Math.min(1, Math.sqrt(L.lamp / 1.5)) * vig[1] * (0.45 + c.brightness * 0.055);
      gl.enable(gl.BLEND); gl.blendFunc(gl.ONE, gl.ONE_MINUS_SRC_COLOR); gl.bindVertexArray(this.empty);
      this.use('glow', { uBox: [...a, b[0] - a[0], b[1] - a[1]], uSize: [3.4, asp], uGlow: (c.film === 'bw' ? [0.8, 0.8, 0.8] : [1, 0.72, 0.42]).map(x => x * g) });
      gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4); gl.disable(gl.BLEND);
    }

    // flame
    if (lit || f.smoke > 0.01) {
      const B = wax ? [v.flameBase[0], v.flameBase[1], wax.flame] : v.flameBase, hgt = 0.054 * (0.78 + 0.36 * f.h) * clamp(Math.sqrt(L.candle), 0.5, 1.12), b0 = scr(B), b1 = scr([B[0] + f.x * 0.010, B[1] + f.y * 0.006, B[2] + hgt]);
      let up = [b1[0] - b0[0], b1[1] - b0[1]]; const side = scr([B[0] + 0.012, B[1], B[2]]), min = Math.hypot(side[0] - b0[0], side[1] - b0[1]) * 1.3, ln = Math.hypot(...up);
      if (ln < min) up = [up[0] * 0.5, -min];
      let soft = 0;
      if (v.fstop) { const d = Math.hypot(...B.map((x, i) => x - v.eye[i])), fm = v.lens / 1000; soft = fm * fm / (v.fstop * (v.focus - fm)) * Math.abs(d - v.focus) / d / 0.036 * asp / crop[0] / 2 / Math.hypot(...up); }
      gl.enable(gl.BLEND); gl.blendFunc(gl.ONE, gl.ONE_MINUS_SRC_COLOR); gl.bindVertexArray(this.empty);
      const m = v.viewProj, near = (m[2] * B[0] + m[6] * B[1] + m[10] * (B[2] + 0.02) + m[14]) / (m[3] * B[0] + m[7] * B[1] + m[11] * (B[2] + 0.02) + m[15]);
      const flame = { uBox: [...b0, ...up], uCrop: crop, uNear: near, uMask1: t.mask1, uF: [this.time, lit ? clamp(Math.pow(L.candle, 0.35), 0, 1.1) * f.b * vig[1] * (0.55 + c.brightness * 0.045) : 0, f.x * 0.10, soft], uTintF: c.film === 'bw' ? [0.75, 0.75, 0.75] : [1, 1, 1], uSmoke: lit ? 0 : f.smoke };
      this.use('flame', { ...flame, uGlowing: 1, uSize: [3.4, asp] }); gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
      if (lit) { gl.enable(gl.DEPTH_TEST); this.use('flame', { ...flame, uGlowing: 0, uSize: [0.75 + soft * 3, asp] }); gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4); gl.disable(gl.DEPTH_TEST); }
      gl.disable(gl.BLEND);
    }
    gl.bindVertexArray(null);
  }

  /** A slow wander, a few pixels a minute: nothing stays on the same pixels. */
  drift() { const t = this.time; return [Math.sin(t / 97) * 0.8, Math.cos(t / 131) * 0.8]; }

  gapRadii() {
    const g = new Array(16).fill(9), b = this.track.bands, v = this.v;
    if (b) for (let i = 1; i < b.length && i <= 16; i++) g[i - 1] = mix(v.grooveOut, v.grooveIn, b[i][0]);
    return g;
  }
}

/** The colour of the cover for the wall light: the hue that is both common and vivid. */
export function coverColour(img) {
  const c = new OffscreenCanvas(24, 24), x = c.getContext('2d'); x.drawImage(img, 0, 0, 24, 24);
  const d = x.getImageData(0, 0, 24, 24).data, bins = Array.from({ length: 12 }, () => [0, 0, 0, 0]);
  for (let i = 0; i < d.length; i += 4) {
    const r = d[i] / 255, g = d[i + 1] / 255, b = d[i + 2] / 255, mx = Math.max(r, g, b), mn = Math.min(r, g, b), s = mx ? (mx - mn) / mx : 0;
    if (mx < 0.12 || s < 0.18) continue;
    let h = mx === r ? ((g - b) / (mx - mn) + 6) % 6 : mx === g ? (b - r) / (mx - mn) + 2 : (r - g) / (mx - mn) + 4;
    const k = bins[Math.floor(h * 2) % 12], w = s * (0.4 + mx); k[0] += w; k[1] += r ** 2.2 * w; k[2] += g ** 2.2 * w; k[3] += b ** 2.2 * w;
  }
  const best = bins.reduce((a, b) => (b[0] > a[0] ? b : a));
  if (best[0] < 2) return [0.80, 0.74, 0.66];
  const rgb = [best[1], best[2], best[3]], m = Math.max(...rgb), sat = rgb.map(v => Math.pow(v / m, 1.35)), lum = 0.2126 * sat[0] + 0.7152 * sat[1] + 0.0722 * sat[2];
  return sat.map(v => v * clamp(0.36 / lum, 0.75, 2.2));
}
