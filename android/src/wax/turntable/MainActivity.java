package wax.turntable;

import android.app.ActivityManager;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.PixelFormat;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;


/** Puts together the room, the music and the remote. */
public class MainActivity extends Activity implements SurfaceHolder.Callback, Player.Listener, Engine.Listener, Pair.Listener {
    private static final int[] SIZES = {1080, 900, 720, 630};
    private static final String[] VIEWS = {"room", "close", "top", "dark"};
    static MainActivity current;

    private Options opt;
    private Engine engine;
    private Player player;
    private Sounds sounds;
    private Ui ui;
    private SurfaceView surface;
    private final Handler h = new Handler(Looper.getMainLooper());
    private Player.Song song;
    private long pausedAt, touchedAt, viewAt;
    private boolean asleep, connected, weak;
    private Pair pair;
    private long leaveAt;
    private final int[] size = new int[2];                   // how small it has to be drawn; the view from close by has one of its own, it is the heaviest

    static String t(String it, String en) { return Options.italian ? it : en; }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        opt = new Options(this);
        ActivityManager.MemoryInfo m = new ActivityManager.MemoryInfo();
        ((ActivityManager) getSystemService(ACTIVITY_SERVICE)).getMemoryInfo(m);
        weak = m.totalMem < 1_300_000_000L;
        if (weak) opt.only30();
        account();
        engine = new Engine(this, opt, this);
        engine.setRefresh(getWindowManager().getDefaultDisplay().getRefreshRate());
        player = new Player(this, this);
        sounds = new Sounds(this);
        sounds.set(opt);
        FrameLayout f = new FrameLayout(this);
        surface = new SurfaceView(this);
        surface.getHolder().setFormat(PixelFormat.RGBX_8888);
        surface.getHolder().addCallback(this);
        f.addView(surface, new FrameLayout.LayoutParams(-1, -1));
        ui = new Ui(this, opt);
        f.addView(ui, new FrameLayout.LayoutParams(-1, -1));
        setContentView(f);
        // a stick starts small: at 1080 its first seconds would stutter, until tooSlow
        for (int i = 0; i < 2; i++) size[i] = Math.max(least(i), Math.min(SIZES.length - 1, Options.prefs(this).getInt("size" + i, 0)));
        sharpness();
        if (opt.spoken) welcome(14_000); else ui.ask(true);
    }

    /** The first time: what the remote does. */
    private void welcome(long in) {
        SharedPreferences p = Options.prefs(this);
        if (!p.getBoolean("seen3", false)) {
            p.edit().putBoolean("seen3", true).apply();
            h.postDelayed(() -> ui.say(t("Giù: atmosfera, luci, vista e meteo\nSu: timer con la candela\nCentro: pausa    Lati: cambia brano\nTieni premuto il centro: suoni del meteo", "Down: mood, lights, view and weather\nUp: candle timer\nCentre: pause    Sides: change song\nHold the centre: weather sounds"), 12_000), in);
        }
    }

    @Override protected void onStart() {
        super.onStart();
        current = this;
        touch();
        player.start();
        sounds.start();
        h.post(tick);
        h.post(burning);
    }

    @Override protected void onStop() {
        super.onStop();
        current = null;
        unpair();
        player.stop();
        sounds.stop();
        h.removeCallbacks(tick);
        h.removeCallbacks(burning);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        player.quit();
        engine.quit();
    }

    @Override public void onWindowFocusChanged(boolean has) {
        super.onWindowFocusChanged(has);
        if (has) getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    /** Something came in over adb: a login or an option. */
    static void changed() {
        MainActivity a = current;
        if (a == null) return;
        boolean was = a.connected;
        a.account();
        if (a.connected && !was) a.ui.say(t("Spotify collegato", "Spotify connected"), 4_000);
        if (a.opt.spoken) a.ui.ask(false);
        a.apply(null);
        a.player.start();
    }

    Options options() { return opt; }

    // ---------- timer: the candle is the clock ----------

    private long timerFrom, timerMs, leftUntil;              // timerMs 0: none
    private boolean burntOut, night;

    private void light(long ms) {
        timerFrom = SystemClock.elapsedRealtime();
        timerMs = ms;
        burntOut = night = false;
        engine.setBurn(0);
        if (opt.num("candle") == 0) { opt.set("candle", "7"); engine.optionsChanged(); }
        ui.running(timerFrom + ms);
    }

    private void newCandle() {
        timerMs = 0;
        burntOut = night = false;
        engine.setBurn(-1);
        ui.running(0);
    }

    /** The button in the middle, on the timer's own screen. */
    private void strike() {
        if (timerMs > 0) { newCandle(); return; }
        light(opt.num("timer") * 60_000L);
        ui.clock(false);
        leftUntil = SystemClock.elapsedRealtime() + 12_000;
        ui.say(t("La candela si spegne alle ", "The candle goes out at ") + ui.until(timerMs), 4_000);
    }

    /** Short ones, to try it: see ConfigReceiver. */
    static void seconds(int s) { MainActivity a = current; if (a != null) { a.touch(); a.light(s * 1000L); } }

    private final Runnable burning = new Runnable() {
        @Override public void run() {
            if (timerMs > 0) engine.setBurn(Math.min(1, (SystemClock.elapsedRealtime() - timerFrom) / (float) timerMs));
            h.postDelayed(this, 250);
        }
    };

    private void tickTimer(long now) {
        long left = timerFrom + timerMs - now;
        if (timerMs > 0 && left <= 0) {
            timerMs = 0;
            burntOut = true;
            engine.setBurn(1);
            engine.blowOut();
            ui.running(0);
            String end = opt.get("timerEnd");
            boolean late = left < -5_000;                    // it ended while the app was away: nobody is waiting for it
            if (end.equals("bell") && !late) sounds.bell();
            if ((end.equals("pause") || end.equals("dark")) && !late && (song == null || song.playing)) {
                if (song != null) { song.playing = false; engine.setPlaying(false); }
                player.playing(false);
            }
            night = end.equals("dark") && !late;
            if (!night) ui.say(t("Tempo scaduto: la candela si è spenta", "Time is up: the candle has gone out"), 9_000);
        }
        String how = opt.get("timerText");
        boolean show = timerMs > 0 && (how.equals("on") || how.equals("last") && left < 300_000 || now < leftUntil);
        ui.left(show ? left > 60_000 ? (left + 59_999) / 60_000 + " min" : (left + 999) / 1000 + " s" : null);
    }

    private void account() {
        connected = Spotify.connected(this);
        opt.info("account", "Spotify", "spotify", !connected ? t("Premi il centro per collegarlo", "Press the centre to connect it")
                : SystemClock.elapsedRealtime() < leaveAt ? t("Premi ancora per scollegarlo", "Press again to disconnect it") : t("Collegato", "Connected"));
    }

    // ---------- Spotify from the phone ----------

    /** On the Spotify line of the menu: connects, or disconnects when pressed twice. */
    private void accountPressed() {
        if (!connected) {
            pair = Pair.open(this, this);
            if (pair == null) { ui.open(false); ui.say(t("La TV non è collegata alla rete di casa.", "The TV is not on your home network."), 6_000); return; }
            ui.pair(pair);
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (now < leaveAt) {
            leaveAt = 0;
            Options.prefs(this).edit().remove("sp_refresh").commit();       // the client id stays: next time only the login is left
            player.start();
        } else {
            leaveAt = now + 5_000;
            h.postDelayed(() -> { account(); ui.wake(); }, 5_050);
        }
        account();
        ui.wake();
    }

    private void unpair() {
        if (pair != null) pair.close();
        pair = null;
        ui.pair(null);
    }

    @Override public void onPairStage(int stage) { touch(); ui.stage(stage); }

    @Override public void onPaired() {
        unpair();
        connected = false;
        changed();
    }

    @Override public void onPairExpired() {
        unpair();
        ui.say(t("Tempo scaduto. Per riprovare apri il menu, poi Spotify.", "Time is up. To try again open the menu, then Spotify."), 8_000);
    }

    // ---------- drawing surface ----------

    @Override public void surfaceCreated(SurfaceHolder s) { }

    @Override public void surfaceChanged(SurfaceHolder s, int format, int w, int hh) { engine.surface(s.getSurface(), w, hh); }

    @Override public void surfaceDestroyed(SurfaceHolder s) { engine.surfaceGone(); }

    /** The room can be drawn smaller than the screen: the television enlarges it at no cost. */
    private void sharpness() {
        String s = opt.get("sharp");
        int lines = s.equals("auto") ? SIZES[size[near()]] : Integer.parseInt(s);
        surface.getHolder().setFixedSize(lines * 16 / 9, lines);
    }

    private int least(int view) { return weak ? 2 + view : 0; }

    private int near() { return opt.get("view").equals("close") ? 1 : 0; }

    @Override public void tooSlow(float fps) {
        h.post(() -> {
            int n = near();
            if (!opt.get("sharp").equals("auto") || size[n] == SIZES.length - 1 || ui.open()) return;
            size[n] = Math.max(size[n] + 1, fps < 20 ? 2 : 0);
            Options.prefs(this).edit().putInt("size" + n, size[n]).apply();
            sharpness();
        });
    }

    @Override public void lightning(float delay, float power) { sounds.thunder(delay, power); }

    // ---------- music ----------

    @Override public void onSong(Player.Song s) {
        boolean change = s != null && (song == null || !song.id.equals(s.id));
        if (s == null || !s.playing) { if (pausedAt == 0) pausedAt = SystemClock.elapsedRealtime(); }
        else { if (pausedAt != 0) touch(); pausedAt = 0; }
        if (s == null) {
            if (song != null) { engine.setTrack(null, false, 0, 1, null, 0); ui.song("", "", false); }
            song = null;
            paint();
            return;
        }
        song = s;
        if (s.cover != null) { engine.setCover(s.cover, s.colour); ui.colour(s.colour); s.cover = null; }
        engine.setTrack(s.id, s.playing, s.pos, s.dur, s.bands, s.band);
        if (change) {
            ui.song(s.title, s.artist, true);
            paint();
            if (opt.get("tour").equals("song") && viewAt != 0) nextView();
            if (viewAt == 0) viewAt = SystemClock.elapsedRealtime();
        }
    }

    @Override public void onLoginNeeded() {
        if (pair == null) ui.say(t("Questi dischi sono inventati.\nPer la tua musica apri il menu, poi Spotify.", "These records are made up.\nFor your music open the menu, then Spotify."), 12_000);
    }

    private void nextView() {
        String v = opt.get("view");
        for (int i = 0; i < 4; i++) if (VIEWS[i].equals(v)) { opt.set("view", VIEWS[(i + 1) % 4]); break; }
        viewAt = SystemClock.elapsedRealtime();
        apply(null);
    }

    /** Once a second: sleep, dimming, change of view. */
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            h.postDelayed(this, 1000);
            long now = SystemClock.elapsedRealtime();
            tickTimer(now);
            tickHour();
            String s = opt.get("sleep");
            boolean sleep = night || pair == null && !s.equals("never") && pausedAt != 0 && now - Math.max(pausedAt, touchedAt) > Integer.parseInt(s) * 60_000L;
            if (sleep != asleep) {
                asleep = sleep;
                if (sleep && !sounds.audible()) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                ui.setAlpha(sleep ? 0 : 1);
            }
            engine.setDim(asleep ? 0 : opt.get("oled").equals("on") && now - touchedAt > 180_000 ? 0.86f : 1);
            if (opt.get("tour").equals("10") && !asleep && !ui.open() && viewAt != 0 && now - viewAt > 600_000) nextView();
        }
    };

    // ---------- clock ----------

    private String hour = "", painted;

    private void tickHour() {
        java.util.Calendar d = java.util.Calendar.getInstance();
        boolean twelve = "en".equals(opt.get("lang")) && !android.text.format.DateFormat.is24HourFormat(this);
        int n = d.get(java.util.Calendar.HOUR_OF_DAY), m = d.get(java.util.Calendar.MINUTE);
        String s = (twelve ? (n + 11) % 12 + 1 : n) + (m < 10 ? ":0" : ":") + m;
        if (s.equals(hour)) return;
        hour = s;
        paint();
    }

    /** What is written on the wall, again only when it changes; the small clock where the wall is not in view. */
    private void paint() {
        boolean room = opt.get("view").equals("room"), large = opt.get("clock").equals("wall");
        ui.hour(opt.get("clock").equals("off") || large && room ? null : hour);
        boolean text = song != null && (!large || opt.get("text").equals("wall"));
        String title = text ? song.title : "", artist = text ? song.artist : "", now = (large ? hour : "") + '\n' + title + '\n' + artist;
        if (now.equals(painted)) return;
        painted = now;
        engine.setText(Ui.wall(this, large ? hour : null, title, artist));
    }

    private void touch() {
        touchedAt = SystemClock.elapsedRealtime();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (engine != null) engine.setDim(1);
        asleep = false;
        if (night) { night = false; if (burntOut) newCandle(); }                       // awake again: a new candle
        if (ui != null) ui.setAlpha(1);
    }

    // ---------- remote ----------

    private void apply(String id) {
        if ("lang".equals(id)) { account(); hour = ""; }
        if (("candle".equals(id) || "preset".equals(id)) && burntOut) newCandle();      // whoever touches the light wants a candle
        engine.optionsChanged();
        sounds.set(opt);
        if (hour.isEmpty()) tickHour(); else paint();
        if (id == null || id.equals("sharp") || id.equals("view")) {
            if ("sharp".equals(id)) { size[0] = least(0); size[1] = least(1); Options.prefs(this).edit().putInt("size0", 0).putInt("size1", 0).apply(); }
            sharpness();
        }
        ui.wake();
    }

    @Override public boolean onKeyDown(int k, KeyEvent e) {
        boolean slept = asleep;
        touch();
        if (slept && k != KeyEvent.KEYCODE_BACK) return true;                  // the first press only wakes it
        switch (k) {
            case KeyEvent.KEYCODE_MEDIA_NEXT: case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD: if (e.getRepeatCount() == 0) player.next(); return true;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS: case KeyEvent.KEYCODE_MEDIA_REWIND: if (e.getRepeatCount() == 0) player.previous(); return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: if (e.getRepeatCount() == 0) toggle(); return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY: player.playing(true); return true;
            case KeyEvent.KEYCODE_MEDIA_PAUSE: player.playing(false); return true;
            case KeyEvent.KEYCODE_MENU: if (pair == null && !ui.asking()) { account(); ui.clock(false); ui.open(!ui.open()); } return true;
        }
        if (ui.asking()) {
            switch (k) {
                case KeyEvent.KEYCODE_DPAD_LEFT: case KeyEvent.KEYCODE_DPAD_RIGHT: case KeyEvent.KEYCODE_DPAD_UP: case KeyEvent.KEYCODE_DPAD_DOWN:
                    if (e.getRepeatCount() == 0) ui.turn();
                    return true;
                case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER:
                    if (e.getRepeatCount() > 0) return true;
                    opt.set("lang", ui.answer());
                    ui.ask(false);
                    account();
                    welcome(1_500);
                    return true;
            }
            return super.onKeyDown(k, e);
        }
        if (pair != null) {
            if (k == KeyEvent.KEYCODE_BACK) { unpair(); return true; }
            return k >= KeyEvent.KEYCODE_DPAD_UP && k <= KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || super.onKeyDown(k, e);
        }
        if (ui.clock()) {
            switch (k) {
                case KeyEvent.KEYCODE_DPAD_DOWN: ui.row(1); return true;
                case KeyEvent.KEYCODE_DPAD_UP: ui.row(-1); return true;
                case KeyEvent.KEYCODE_DPAD_LEFT: case KeyEvent.KEYCODE_DPAD_RIGHT: ui.turnRow(k == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1); return true;
                case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER: if (e.getRepeatCount() == 0) strike(); return true;
                case KeyEvent.KEYCODE_BACK: ui.clock(false); return true;
            }
            return super.onKeyDown(k, e);
        }
        if (!ui.open()) {
            switch (k) {
                case KeyEvent.KEYCODE_DPAD_RIGHT: if (e.getRepeatCount() == 0) player.next(); return true;
                case KeyEvent.KEYCODE_DPAD_LEFT: if (e.getRepeatCount() == 0) player.previous(); return true;
                case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER: e.startTracking(); return true;      // pause on release, sounds when held
                case KeyEvent.KEYCODE_DPAD_DOWN: account(); ui.open(true); return true;
                case KeyEvent.KEYCODE_DPAD_UP: ui.clock(true); return true;
            }
            return super.onKeyDown(k, e);
        }
        switch (k) {
            case KeyEvent.KEYCODE_DPAD_DOWN: ui.move(1); return true;
            case KeyEvent.KEYCODE_DPAD_UP: ui.move(-1); return true;
            case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER:
                if (!ui.current().id.equals("account")) ui.nextSection(); else if (e.getRepeatCount() == 0) accountPressed();
                return true;
            case KeyEvent.KEYCODE_BACK: ui.open(false); return true;
            case KeyEvent.KEYCODE_DPAD_LEFT: case KeyEvent.KEYCODE_DPAD_RIGHT: {
                Options.Row r = ui.current();
                if (r.id.equals("account") || !opt.step(r, k == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1)) return true;
                viewAt = SystemClock.elapsedRealtime();
                apply(r.id);
                return true;
            }
        }
        return super.onKeyDown(k, e);
    }

    @Override public boolean onKeyLongPress(int k, KeyEvent e) {
        if (k != KeyEvent.KEYCODE_DPAD_CENTER && k != KeyEvent.KEYCODE_ENTER || ui.open()) return super.onKeyLongPress(k, e);
        if (opt.get("weather").equals("clear") && opt.get("noise").equals("none")) {
            ui.say(t("Nessun suono scelto.\nGiù, poi Meteo", "No sound chosen.\nDown, then Weather"), 5_000);
            return true;
        }
        boolean on = opt.get("sounds").equals("on");
        opt.set("sounds", on ? "off" : "on");
        apply("sounds");
        ui.say(on ? t("Suoni del meteo spenti", "Weather sounds off") : t("Suoni del meteo accesi", "Weather sounds on"), 2_500);
        return true;
    }

    @Override public boolean onKeyUp(int k, KeyEvent e) {
        if ((k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER) && e.isTracking()) {
            if (!e.isCanceled() && (e.getFlags() & KeyEvent.FLAG_CANCELED_LONG_PRESS) == 0 && !ui.open()) toggle();
            return true;
        }
        return super.onKeyUp(k, e);
    }

    /** The needle answers at once; Spotify follows. */
    private void toggle() {
        if (song == null) { player.playing(true); return; }
        song.playing = !song.playing;
        if (song.playing && burntOut) newCandle();          // music again: a new candle
        engine.setPlaying(song.playing);
        player.playing(song.playing);
    }
}
