package wax.turntable;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;

import java.util.ArrayDeque;

/** Follows Spotify on a thread of its own: one request at a time, never piled up. Without an account it plays four invented records. */
final class Player {
    static final class Song {
        String id, title, artist;
        boolean playing, demo;
        long pos, dur;
        float[][] bands;
        int band;
        Bitmap cover;             // only when it changed
        float[] colour;
        String coverUrl;
    }

    interface Listener {
        /** On the main thread. Null: nothing is playing. */
        void onSong(Song s);
        void onLoginNeeded();
    }

    private final Context c;
    private final Spotify api;
    private final Listener listener;
    private final HandlerThread thread = new HandlerThread("wax-player");
    private final Handler h, main = new Handler(Looper.getMainLooper());
    private boolean on, demo;
    private String albumId;
    private Spotify.Album album;
    private int demoSong, misses, still;
    private final ArrayDeque<Integer> soon = new ArrayDeque<>();
    private float pace = 1;                                  // slower for a while after Spotify has asked for calm

    // The next song is ready before it is needed: it goes on at once, and Spotify confirms later. Shared with the main thread.
    private final Object lock = new Object();
    private Song ahead;
    private String nowId, coverUrl, guessFrom;
    private long guessUntil, wantUntil;
    private boolean want;
    private String looked;
    private boolean late;
    private long demoAt;
    private boolean demoPlaying = true, told;

    Player(Context c, Listener l) {
        this.c = c.getApplicationContext();
        api = new Spotify(c);
        listener = l;
        thread.start();
        h = new Handler(thread.getLooper());
    }

    void start() { h.post(() -> { on = true; forget(); round(); }); }

    private void forget() { synchronized (lock) { coverUrl = nowId = guessFrom = looked = null; ahead = null; } }

    void stop() { h.post(() -> { on = false; h.removeCallbacksAndMessages(null); }); }

    void quit() { thread.quitSafely(); }

    void next() {
        jump();
        command(() -> { if (demo) demo(demoSong + 1); else api.next(); });
    }

    /** Puts on the next song, if it is known. From any thread. */
    private boolean jump() {
        Song a;
        synchronized (lock) {
            a = ahead;
            if (a == null || nowId == null) return false;
            ahead = null;
            guessFrom = nowId;
            guessUntil = SystemClock.elapsedRealtime() + 3000;
            nowId = a.id;
            if (a.coverUrl != null && a.coverUrl.equals(coverUrl)) a.cover = null;
            else if (a.cover != null) coverUrl = a.coverUrl;
        }
        a.playing = true;
        a.pos = 0;
        if (Looper.myLooper() == main.getLooper()) listener.onSong(a); else main.post(() -> listener.onSong(a));
        return true;
    }

    void previous() { command(() -> { if (demo) demo(demoSong + 3); else api.previous(); }); }

    void playing(boolean play) {
        synchronized (lock) { want = play; wantUntil = SystemClock.elapsedRealtime() + 2000; }
        command(() -> {
            if (demo) {
                if (play == demoPlaying) return;
                if (play) demoAt = SystemClock.elapsedRealtime() - demoAt;       // while paused it holds the position
                else demoAt = SystemClock.elapsedRealtime() - demoAt;
                demoPlaying = play;
                tellDemo(false);
            } else if (play) api.play(); else api.pause();
        });
    }

    /** Runs a command, then looks at the result as soon as Spotify has it, and once more to be sure. */
    private void command(Runnable r) {
        h.post(() -> {
            r.run();
            if (demo) return;
            soon.clear();
            soon.add(600);
            soon.add(1000);
            h.removeCallbacks(round);
            h.removeCallbacks(turn);
            h.postDelayed(round, 300);
        });
    }

    private final Runnable round = this::round;
    /** The song ends now. */
    private final Runnable turn = this::turn;

    private void turn() { h.postDelayed(round, jump() ? 700 : 250); }

    private void round() {
        h.removeCallbacks(round);
        if (!on) return;
        if (!Spotify.connected(c)) {
            if (!told) { told = true; main.post(listener::onLoginNeeded); }
            if (!demo) { demo = true; demo(0); }
            else if (demoPlaying && SystemClock.elapsedRealtime() - demoAt > Demo.LENGTH) demo(demoSong + 1);
            h.postDelayed(round, 2000);
            return;
        }
        if (demo) { demo = false; forget(); }
        told = false;
        long wait = 5000;
        Spotify.State s = api.state();
        long at = SystemClock.elapsedRealtime();
        if (!Spotify.connected(c)) { h.post(round); return; }                    // revoked just now
        if (s.ok) {
            misses = 0;
            pace = Math.max(1, pace - 0.02f);
            if (s.active && s.id != null && !s.id.isEmpty()) {
                boolean old;
                synchronized (lock) {
                    old = guessFrom != null && guessFrom.equals(s.id) && !s.id.equals(nowId) && at < guessUntil;       // Spotify has not caught up yet
                    if (!old) guessFrom = null;
                }
                wait = old ? 500 : show(s, at);
                if (wait == 0) return;                                           // the end of the song is near: see turn
            } else {
                forget();
                main.post(() -> listener.onSong(null));
                wait = still++ < 60 ? 5000 : 8000;
            }
        } else if (api.waiting() > 0) {
            pace = Math.min(4, pace * 2);
            wait = 200;                                                          // plus the pause Spotify asked for, below
        } else if (s.denied) {
            wait = 10_000;
        } else {
            wait = Math.min(60_000, 5000L << Math.min(4, misses++));
        }
        h.postDelayed(round, (soon.isEmpty() ? (long) (wait * pace) : soon.poll()) + api.waiting());
    }

    /** Shows what Spotify says; how long to wait before looking again, or 0 when the end of the song will tell. */
    private long show(Spotify.State s, long at) {
        String shown;
        synchronized (lock) { shown = coverUrl; }
        Song g = prepare(s, shown);
        synchronized (lock) {
            if (guessFrom != null) return 300;                                   // the remote has moved on while the cover was loading
            nowId = g.id;
            if (g.cover != null) coverUrl = g.coverUrl;
            if (at < wantUntil) g.playing = want;
        }
        if (g.playing) g.pos += SystemClock.elapsedRealtime() - at;              // the cover took a moment
        main.post(() -> listener.onSong(g));
        if (!g.playing) return still++ < 100 ? 3000 : 6000;
        still = 0;
        long left = s.duration - s.progress - (SystemClock.elapsedRealtime() - at);
        // what comes next, once at the start and once near the end, when the queue may have changed
        if (!s.id.equals(looked)) { looked = s.id; late = false; synchronized (lock) { ahead = null; } h.post(this::lookAhead); }
        else if (!late && left < 15_000 && s.duration > 40_000) { late = true; h.post(this::lookAhead); }
        if (left < 2000 && left > -500 && soon.isEmpty()) { h.postDelayed(turn, Math.max(0, left) + 60); return 0; }
        return left < 0 ? 3000 : Math.min(2000, Math.max(500, left - 1000));
    }

    /** One look every two seconds: Spotify has no way to call us. This is what makes a change of song instant all the same. */
    private void lookAhead() {
        String of, shown;
        synchronized (lock) { of = nowId; shown = coverUrl; }
        if (!on || of == null) return;
        Spotify.State q = api.queued();
        Song g = q == null ? null : prepare(q, shown);
        synchronized (lock) { if (of.equals(nowId)) ahead = g; }
    }

    /** A song with its place on the record, and its cover when it is not the one already shown. */
    private Song prepare(Spotify.State s, String shown) {
        Song g = new Song();
        g.id = s.id;
        g.title = s.title;
        g.artist = s.artist;
        g.playing = s.playing;
        g.pos = s.progress;
        g.dur = s.duration;
        g.coverUrl = s.artUrl;
        if (s.albumId != null && !s.albumId.equals(albumId)) {
            Spotify.Album a = s.albumId.equals(otherId) ? other : api.album(s.albumId);
            otherId = albumId;                                                   // the two last ones are kept: now and next
            other = album;
            albumId = s.albumId;
            album = a;
        }
        float[][] b = album != null && s.albumId != null ? album.bands.get(s.id) : null;
        if (b != null) { g.bands = b; g.band = album.index.get(s.id); }
        else even(g, s);
        if (s.artUrl != null && !s.artUrl.equals(shown)) {
            g.cover = api.cover(s.artUrl);
            if (g.cover != null) g.colour = Colour.of(g.cover);
        }
        return g;
    }

    private String otherId;
    private Spotify.Album other;

    /** When Spotify does not list the record: songs of equal length, up to seven a side. */
    private static void even(Song g, Spotify.State s) {
        int sides = (s.total + 6) / 7, per = (s.total + sides - 1) / sides, n = Math.min(per, 7), i = (s.track - 1) % n;
        g.bands = new float[n][];
        for (int k = 0; k < n; k++) g.bands[k] = new float[]{k / (float) n, (k + 1) / (float) n};
        g.band = i;
    }

    private void demo(int i) {
        demoSong = i % Demo.SONGS.length;
        demoAt = demoPlaying ? SystemClock.elapsedRealtime() : 0;
        tellDemo(true);
    }

    private void tellDemo(boolean cover) {
        Song g = new Song();
        g.demo = true;
        g.id = "demo" + demoSong;
        g.title = Demo.SONGS[demoSong][0];
        g.artist = Demo.SONGS[demoSong][1];
        g.playing = demoPlaying;
        g.dur = Demo.LENGTH;
        g.pos = demoPlaying ? SystemClock.elapsedRealtime() - demoAt : demoAt;
        g.bands = Demo.BANDS;
        g.band = demoSong;
        if (cover) { g.cover = Demo.cover(demoSong); g.colour = Colour.of(g.cover); }
        main.post(() -> listener.onSong(g));
    }
}
