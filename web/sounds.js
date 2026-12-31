// The sounds of the weather and the background noises, on their own volume. Same mix as Sounds.java.
const LOOPS = ['rain', 'storm', 'wind', 'snow'], NOISE = { white: 0.032, pink: 0.045, brown: 0.063 };

export class Sounds {
  constructor() { this.want = {}; this.buf = {}; this.on = {}; this.last = 0; }

  /** Browsers let a page play only after a key or a click. */
  wake() {
    if (this.ctx) { if (this.ctx.state === 'suspended') this.ctx.resume(); return; }
    this.ctx = new AudioContext({ sampleRate: 48000 }); this.out = this.ctx.createGain(); this.out.gain.value = 0;
    const lim = this.ctx.createWaveShaper(), n = 2049, c = new Float32Array(n);
    for (let i = 0; i < n; i++) { const x = (i / (n - 1) * 2 - 1) * 2, a = Math.abs(x); c[i] = Math.sign(x) * (a > 0.7 ? 0.7 + 0.3 * Math.tanh((a - 0.7) / 0.3) : a); }
    lim.curve = c; const half = this.ctx.createGain(); half.gain.value = 0.5; this.out.connect(half).connect(lim).connect(this.ctx.destination);
    this.apply(this.want);
  }

  get audible() { const w = this.want; return w.sounds === 'on' && +w.weatherVol > 0 && (w.weather !== 'clear' || w.noise !== 'none'); }

  apply(cfg) {
    this.want = { weather: cfg.weather, noise: cfg.noise, sounds: cfg.sounds, weatherVol: +cfg.weatherVol };
    if (!this.ctx) return;
    const w = this.want, now = this.ctx.currentTime;
    this.out.gain.setTargetAtTime(w.sounds === 'on' ? 1.6 * (w.weatherVol / 10) ** 2 : 0, now, 0.25);
    this.play('weather', LOOPS.includes(w.weather) ? w.weather : null); this.play('noise', NOISE[w.noise] ? w.noise : null);
    if (w.weather !== 'storm') { for (const g of this.thunders || []) g.gain.setTargetAtTime(0, now, 0.5); this.thunders = []; }
    if (w.weather === 'storm') for (let i = 1; i < 7; i++) this.load('thunder-' + i);
  }

  load(name) { return this.buf[name] ??= NOISE[name] ? Promise.resolve(this.noise(name)) : fetch(`sounds/${name}.ogg`).then(r => r.arrayBuffer()).then(b => this.ctx.decodeAudioData(b)); }

  noise(name) {
    const n = 48000 * 12, b = this.ctx.createBuffer(2, n, 48000), join = 4800;
    for (let c = 0; c < 2; c++) {
      const x = new Float32Array(n + join); let p = 0, q = 0, r = 0, sum = 0;
      for (let i = 0; i < x.length; i++) {
        const w = Math.random() * 2 - 1;
        if (name === 'white') x[i] = w; else if (name === 'pink') { p = 0.99765 * p + w * 0.0990460; q = 0.96300 * q + w * 0.2965164; r = 0.57000 * r + w * 1.0526913; x[i] = p + q + r + w * 0.1848; } else { p = 0.996 * p + 0.05 * w; x[i] = p; }
        sum += x[i] * x[i];
      }
      const g = NOISE[name] / Math.sqrt(sum / x.length), d = b.getChannelData(c);
      for (let i = 0; i < n; i++) { const t = Math.min(1, i / join); d[i] = g * (x[i] * Math.sqrt(t) + (t < 1 ? x[n + i] * Math.sqrt(1 - t) : 0)); }
    }
    return b;
  }

  /** One sound per place; the old one fades while the new one rises. */
  async play(place, name) {
    const cur = this.on[place]; if ((cur?.name || null) === name) return;
    const me = this.on[place] = name ? { name } : null, ctx = this.ctx;
    if (cur?.gain) { cur.gain.gain.setTargetAtTime(0, ctx.currentTime, 0.5); cur.src.stop(ctx.currentTime + 4); }
    if (!name) return;
    const b = await this.load(name); if (this.on[place] !== me) return;
    me.src = ctx.createBufferSource(); me.src.buffer = b; me.src.loop = true; me.gain = ctx.createGain(); me.gain.gain.value = 0; me.gain.gain.setTargetAtTime(1, ctx.currentTime, 0.7);
    me.src.connect(me.gain).connect(this.out); me.src.start();
  }

  /** When the candle goes out: two strokes of a bell, on their own volume. Same as Sounds.java. */
  bell() {
    this.wake(); const ctx = this.ctx, n = 48000 * 9, b = ctx.createBuffer(1, n, 48000), d = b.getChannelData(0);
    for (const [ratio, amp, tail] of [[0.5, 0.30, 3.2], [1, 0.50, 2.6], [1.19, 0.22, 2.0], [1.5, 0.12, 1.6], [2, 0.20, 1.3], [2.51, 0.10, 0.9], [3.01, 0.06, 0.6], [4.1, 0.04, 0.35]])
      for (const [at, k] of [[0, 1], [2.4, 0.7]]) for (let i = 0, o = Math.round(at * 48000); o + i < n; i++) { const t = i / 48000; d[o + i] += 0.24 * k * amp * Math.min(1, t / 0.004) * Math.exp(-t / tail) * Math.sin(2 * Math.PI * 392 * ratio * t); }
    for (let i = 0; i < 24000; i++) d[n - 1 - i] *= i / 24000;
    const s = ctx.createBufferSource(); s.buffer = b; s.connect(ctx.destination); s.start();
  }

  /** The nearer the lightning, the sooner and the sharper. */
  async thunder(delay, power) {
    if (!this.ctx || !this.audible) return;
    const at = this.ctx.currentTime + delay; let k; do k = (power > 0.62 ? 1 : 4) + Math.floor(Math.random() * 3); while (k === this.last); this.last = k;
    const b = await this.load('thunder-' + k); if (this.want.weather !== 'storm') return; const s = this.ctx.createBufferSource(), g = this.ctx.createGain(); g.gain.value = 0.45 + 0.65 * power;
    s.buffer = b; (this.thunders ??= []).push(g); s.onended = () => { this.thunders = this.thunders.filter(x => x !== g); }; s.connect(g).connect(this.out); s.start(Math.max(at, this.ctx.currentTime));
  }
}
