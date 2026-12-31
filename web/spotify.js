// Spotify Web API for the preview, with the Client ID of your own app (PKCE: no secret). Same behaviour as Spotify.java and Player.java.
const KEY = 'wax-spotify', PENDING = 'wax-login', REDIRECT = 'http://127.0.0.1:8888/callback', SIDE = 24 * 60000;
const SCOPES = 'user-read-currently-playing user-read-playback-state user-modify-playback-state';
const b64 = b => btoa(String.fromCharCode(...new Uint8Array(b))).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
const random = n => b64(crypto.getRandomValues(new Uint8Array(n)));
const sleep = ms => new Promise(r => setTimeout(r, ms));

/** The songs of a record on its sides, by their real length: id -> { bands: [[from, to]...], index }. 0 is the rim, 1 the label. */
export function layOut(tracks) {
  const total = tracks.reduce((a, t) => a + t.duration_ms, 0), sides = Math.max(1, Math.ceil(total / SIDE)), each = total / sides, out = new Map();
  for (let from = 0, side = 0; from < tracks.length; side++) {
    let to = from, len = 0;
    while (to < tracks.length) {
      const d = tracks[to].duration_ms;
      if (to > from && side < sides - 1 && len + d / 2 > each) break;
      len += d; to++;
    }
    const used = Math.min(1, Math.max(0.55, len / SIDE)), bands = []; let x = 0;
    for (let i = from; i < to; i++) { const w = used * tracks[i].duration_ms / Math.max(1, len); bands.push([x, x + w]); x += w; }
    for (let i = from; i < to; i++) out.set(tracks[i].id, { bands, index: i - from });
    from = to;
  }
  return out;
}

const t = (it, en) => document.documentElement.lang === 'en' ? en : it;
export class Spotify {
  constructor() { try { this.s = JSON.parse(localStorage.getItem(KEY)); } catch { this.s = null; } this.quiet = 0; }
  get connected() { return !!this.s?.refresh; }
  keep(s) { this.s = s; this.access = null; if (s) localStorage.setItem(KEY, JSON.stringify(s)); else localStorage.removeItem(KEY); }

  /** Leaves for Spotify's own page; it comes back to finish(). */
  async login(client) {
    if (!/^[0-9a-f]{32}$/.test(client)) throw new Error(t('Il Client ID ha 32 caratteri, da 0 a 9 e da a fino a f.', 'The Client ID has 32 characters, 0 to 9 and a to f.'));
    const app = window.__TAURI__?.core, BUSY = t('La porta 8888 è occupata da un altro programma: chiudilo e riprova.', 'Another program is using port 8888: close it and try again.');          // app: the program for the PC
    if (!app) {
      const r = await fetch('/spotify/listen', { method: 'POST' }).catch(() => null);
      if (r?.status === 409) throw new Error(BUSY);
      if (!r?.ok) throw new Error(t('Avvia l\'anteprima con: python anteprima.py', 'Start the preview with: python anteprima.py'));
    }
    const verifier = random(64), state = random(16);
    sessionStorage.setItem(PENDING, JSON.stringify({ client, verifier, state }));
    const url = 'https://accounts.spotify.com/authorize?' + new URLSearchParams({ client_id: client, response_type: 'code', redirect_uri: REDIRECT, scope: SCOPES, state,
      code_challenge_method: 'S256', code_challenge: b64(await crypto.subtle.digest('SHA-256', new TextEncoder().encode(verifier))) });
    if (!app) { location.href = url; return; }
    // the login happens in the browser of the user; its answer comes back here
    const back = await app.invoke('spotify_login', { url }).catch(e => { throw new Error(e === 'busy' ? BUSY : t('Spotify non ha risposto. Premi di nuovo Continua su Spotify.', 'No answer from Spotify. Press Continue on Spotify again.')); });
    await this.finish(new URLSearchParams(back));
    if (!this.connected) throw new Error(t('Accesso non riuscito. Riprova.', 'The login did not work. Try again.'));
  }

  async finish(q) {
    const p = JSON.parse(sessionStorage.getItem(PENDING) || 'null'); sessionStorage.removeItem(PENDING);
    if (!p || q.get('state') !== p.state) return;                        // not a login started here
    if (!q.get('code')) throw new Error(t('Accesso a Spotify annullato.', 'Spotify login cancelled.'));
    const r = await fetch('https://accounts.spotify.com/api/token', { method: 'POST', body: new URLSearchParams({ grant_type: 'authorization_code', code: q.get('code'), redirect_uri: REDIRECT, client_id: p.client, code_verifier: p.verifier }) });
    if (!r.ok) throw new Error(t('Spotify ha rifiutato l\'accesso. Controlla il Client ID e il Redirect URI.', 'Spotify refused the login. Check the Client ID and the Redirect URI.'));
    const j = await r.json(); this.keep({ client: p.client, refresh: j.refresh_token }); this.access = j.access_token; this.until = Date.now() + (j.expires_in - 120) * 1000;
  }

  /** One renewal at a time: Spotify may change the refresh token at each one. */
  token() {
    if (this.access && Date.now() < this.until) return this.access;
    return this.renewing ??= (async () => {
      const r = await fetch('https://accounts.spotify.com/api/token', { method: 'POST', body: new URLSearchParams({ grant_type: 'refresh_token', refresh_token: this.s.refresh, client_id: this.s.client }) });
      const j = await r.json().catch(() => ({}));
      if (!r.ok) { if (j.error === 'invalid_grant') this.keep(null); throw new Error('token ' + r.status); }
      if (j.refresh_token) this.keep({ ...this.s, refresh: j.refresh_token });
      this.until = Date.now() + (j.expires_in - 120) * 1000; return this.access = j.access_token;
    })().finally(() => { this.renewing = null; });
  }

  async call(method, path, body, again = true) {
    if (Date.now() < this.quiet) return { status: 429 };
    const r = await fetch('https://api.spotify.com/v1' + path, { method, headers: { Authorization: 'Bearer ' + await this.token() }, body: body && JSON.stringify(body) });
    if (r.status === 401 && again) { this.access = null; return this.call(method, path, body, false); }
    if (r.status === 429) this.quiet = Date.now() + 1000 * Math.max(1, +(r.headers.get('Retry-After') || 15));
    const t = r.status === 200 ? await r.text() : ''; let json = null; try { json = t ? JSON.parse(t) : null; } catch { /* some commands answer with plain text */ }
    return { status: r.status, json };
  }

  // ---------- following what plays ----------

  /** A song with everything there is to show: its place on the record and its cover, asked for together. The last few are kept. */
  async prepare(it) {
    const al = it.album || it.show, id = it.id || it.uri, keep = this.kept ??= new Map();
    const once = (key, get) => { let p = keep.get(key); if (!p) { p = get(); keep.set(key, p); p.then(x => { if (!x) keep.delete(key); }); if (keep.size > 8) keep.delete(keep.keys().next().value); } return p; };
    const img = (al?.images || []).slice().sort((a, b) => (b.width || 640) - (a.width || 640)).find(x => (x.width || 640) <= 640) || al?.images?.[0];
    const [songs, art] = await Promise.all([
      it.album?.id && once(it.album.id, async () => { const t = await this.call('GET', `/albums/${it.album.id}/tracks?limit=50`).catch(() => null); return t?.status === 200 && t.json?.items?.length ? layOut(t.json.items) : null; }),
      img?.url && once(img.url, () => picture(img.url))]);
    const n = Math.min(7, Math.max(1, it.album?.total_tracks || 1)), even = { bands: Array.from({ length: n }, (_, i) => [i / n, (i + 1) / n]), index: ((it.track_number || 1) - 1) % n };
    return { id, title: it.name, artist: (it.artists || []).slice(0, 3).map(a => a.name).join(', ') || al?.name || '', dur: it.duration_ms || 1, art, url: art && img.url, ...(songs?.get(id) || even) };
  }

  /** Tells the room, with the cover only when it is another one. */
  tell(song) { this.now = song; this.on(song.url && song.url !== this.shown ? { ...song, cover: song.art } : song); if (song.url) this.shown = song.url; }

  /** The next song in the queue is known: it goes on at once, and Spotify confirms later. */
  jump() {
    const next = this.ahead; if (!next || !this.now) return false;
    this.ahead = null; this.guess = { from: this.now.id, until: performance.now() + 3000 };
    this.tell({ ...next, playing: true, pos: 0, at: performance.now() }); return true;
  }

  async lookAhead() {
    const of = this.now.id, r = await this.call('GET', '/me/player/queue').catch(() => null), it = r?.status === 200 && r.json?.queue?.[0];
    const song = it ? await this.prepare(it) : null; if (this.now?.id === of) this.ahead = song;
  }

  /** Calls on(song) at every change, on(null) when nothing plays. One look every two seconds: Spotify has no way to call us. */
  async follow(on) {
    let misses = 0, still = 0, looked = null, late = false; this.on = on; this.now = this.ahead = this.guess = this.shown = null; this.pace = 1; this.soon = [];
    while (this.connected) {
      let wait = 5000;
      try {
        const r = await this.call('GET', '/me/player?additional_types=episode'), j = r.json, it = j?.item, at = performance.now();
        if (r.status === 200 && it) {
          misses = 0; if (this.pace > 1) this.pace = Math.max(1, this.pace - 0.02);
          const id = it.id || it.uri, old = this.guess && id === this.guess.from && this.guess.from !== this.now?.id && at < this.guess.until;       // Spotify has not caught up yet
          if (old) wait = 500;
          else {
            this.guess = null;
            const same = this.now?.id === id && this.now.url, playing = this.want && at < this.want.until ? this.want.playing : j.is_playing, song = same ? this.now : await this.prepare(it);
            if (this.guess) continue;                                    // the remote has moved on while the cover was loading
            this.tell({ ...song, playing, pos: j.progress_ms || 0, at });
            const left = song.dur - (j.progress_ms || 0) - (performance.now() - at);
            if (playing) {
              still = 0;
              // what comes next, once at the start and once near the end, when the queue may have changed
              if (looked !== id) { looked = id; late = false; this.ahead = null; this.lookAhead(); } else if (!late && left < 15000 && song.dur > 40000) { late = true; this.lookAhead(); }
              if (left < 2000 && left > -500) { await this.nap(left + 60); if (this.now?.id === id && !this.soon.length && this.jump()) wait = 700; else wait = 250; }
              else wait = left < 0 ? 3000 : Math.min(2000, left - 1000);
            } else wait = still++ < 100 ? 3000 : 6000;
          }
        } else if (r.status === 200 || r.status === 204) { misses = 0; this.now = this.ahead = this.shown = null; looked = null; on(null); wait = still++ < 60 ? 5000 : 8000; }
        else if (r.status === 429) { this.pace = Math.min(4, this.pace * 2); wait = 200; }                   // plus the pause Spotify asked for, below
        else wait = r.status === 403 ? 10000 : Math.min(60000, 5000 * 2 ** Math.min(4, misses++));
      } catch { wait = Math.min(60000, 5000 * 2 ** Math.min(4, misses++)); }
      if (!this.connected) break;
      if (this.soon.length) wait = this.soon.shift(); else wait *= this.pace * (document.hidden || this.away ? 3 : 1);
      await this.nap(wait + Math.max(0, this.quiet - Date.now()));
    }
    on(undefined);                                                       // the access was revoked or given up
  }

  nap(ms) { return Promise.race([sleep(ms), new Promise(r => { this.poke = r; })]); }

  async command(method, path, body) {
    const r = await this.call(method, path, body).catch(() => ({ status: 0 }));
    this.soon = [600, 1000]; setTimeout(() => this.poke?.(), 300); return r.status >= 200 && r.status < 300;
  }
  next() { this.jump(); return this.command('POST', '/me/player/next'); }
  previous() { return this.command('POST', '/me/player/previous'); }
  pause() { this.want = { playing: false, until: performance.now() + 2000 }; return this.command('PUT', '/me/player/pause'); }
  async play() {
    this.want = { playing: true, until: performance.now() + 2000 };
    if (await this.command('PUT', '/me/player/play')) return true;
    const ds = (await this.call('GET', '/me/player/devices').catch(() => null))?.json?.devices?.filter(d => !d.is_restricted) || [];
    return ds.length > 0 && this.command('PUT', '/me/player', { device_ids: [ds[0].id], play: true });
  }
}

async function picture(url) {
  try { return await createImageBitmap(await (await fetch(url)).blob()); } catch { return null; }
}
