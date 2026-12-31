package wax.turntable;

import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;
import android.view.Choreographer;
import android.view.Surface;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Calendar;
import java.util.HashMap;
import java.util.Map;

import static android.opengl.GLES30.*;

/**
 * Draws the room from its baked lights, on a thread of its own. Same steps and same shaders as web/engine.js.
 * All public methods can be called from any thread.
 */
final class Engine implements Choreographer.FrameCallback {
    interface Listener {
        /** The stick cannot keep up at this size: called on the drawing thread. */
        void tooSlow(float fps);

        /** Lightning outside: the thunder comes after that many seconds. */
        void lightning(float delay, float power);
    }

    private static final String TAG = "Wax";
    private static final float WALL_Y = 0.36f, EK = 0.5f, SK = 0.5f, GAIN = 0.20f, ZOOM = 0.9375f, ASPECT = 16 / 9f;
    private static final float SLIDE = 1.7f, FAR = 1.25f;       // seconds a new sleeve takes to arrive, and from how many sleeves away
    private static final String[] LAMPS = {"lamp", "window", "wash", "spot"};
    private static final String[] PROBES = {"candleA", "candleB", "candleC", "lamp", "window", "wash", "spot"};
    private static final String[] PLATES = {"candle", "candle-move", "lamp", "window", "wash", "spot", "mask0", "mask1", "mask2"};
    private static final int CANDLE = 0, LAMP = 1, WINDOW = 2, WASH = 3, SPOT = 4;

    private final AssetManager assets;
    private final Options opt;
    private final Listener listener;
    private final HandlerThread thread = new HandlerThread("wax-gl", android.os.Process.THREAD_PRIORITY_DISPLAY);
    private final Handler h;

    // EGL
    private EGLDisplay dpy;
    private EGLContext ctx;
    private EGLConfig config;
    private EGLSurface win = EGL14.EGL_NO_SURFACE;
    private int W, H;
    private boolean running, asleep;
    private long turnNs;                                    // when the last frame was due
    private long lastNs;

    // programs, geometry, textures
    private Prog pFilm, pFlick, pShadow, pStill, pStillSky, pCompose, pWeather, pEnv, pArm, pFlame, pGlow, pPaper, pSleeve, pSleeveSky, pBurn, pBurnSky, pPane;
    private int emptyVao, armVao, armCount, white, black, same, cover, text, skyTex, rainTex, sheen, noise, lut, lutFbo;
    private float lutContrast, lutColour;
    private Target still, back, shadow, flick, env, paper, pane;
    private View v;
    private String wanted;

    // what is being shown
    private double time;                                    // hours on end: a float would start to stutter
    private float spin, angle, fade, fadeTo = 1, dim = 1, dimTo = 1, moved;
    private boolean dirty = true, hasCover, wasLit, cue;
    private final float[] lit = new float[5], goal = new float[5], wash = {1, .5f, .2f}, album = {1, .5f, .2f}, w = {.33f, .33f, .34f};
    private float fx, fy, fh = .4f, fvx, fvy, gust, fb = 1, smoke;
    private float armDeg = 272, lift;
    private String trackId;

    // the sleeve on its way: the texture, the next in line, the one it covers; 0 none
    private int arriving, waiting, covered, sCover, shownCover;
    private float slideT, slideX, slideY, slideV, slideLeft;

    // the candle as a timer: 0 new, 1 burnt down, below 0 always new
    private float burn = -1, burnt = -9, after = -1, waxH, waxF, waxLow, flameZ;
    private boolean leave, out;
    private Wax wax;
    private final float[] rim = new float[3], rimA = new float[3], rimB = new float[3], foot = new float[2];
    private boolean playing;
    private long pos, dur = 1, at;
    private float[][] bands;
    private int band;

    // options, read once when they change
    private int candleN, flickerN, spotN, washN, lampN, windowN, brightnessN;
    private float rpm;
    private boolean oled, wallText, bw, fast;
    private String windowColor, washColor, weather = "clear";
    private float[] plinth, metal, wall, desk, waxC, film0;

    // weather outside: 0 clear, 1 rain, 2 snow, 3 wind
    private int skyType;
    private float skyW, air = 1, daylight = 1, cold, flash, boltPower;
    private double boltNext = 6, boltAt = -9;
    private boolean boltTwice;

    // frame rate
    private int counted;
    private float slowFor, countedFor, fps, refresh = 60;

    // time of each step, in the log: adb shell setprop log.tag.Wax DEBUG, then open the app again
    private final boolean timing = Log.isLoggable(TAG, Log.DEBUG);
    private static final String[] STEPS = {"flick", "still", "env", "screen"};
    private final long[] spent = new long[STEPS.length];
    private final int[] times = new int[STEPS.length];
    private long mark;

    private void took(int step) {
        if (!timing) return;
        glFinish();
        long n = System.nanoTime();
        spent[step] += n - mark;
        times[step]++;
        mark = n;
    }

    private void report() {
        if (!timing) return;
        StringBuilder b = new StringBuilder(v.name + " " + W + "x" + H + String.format(" %.1f fps |", fps));
        for (int i = 0; i < STEPS.length; i++) if (times[i] > 0) b.append(String.format(" %s %.1f ms x%d |", STEPS[i], spent[i] / 1e6 / times[i], times[i]));
        Log.d(TAG, b.toString());
        Arrays.fill(spent, 0);
        Arrays.fill(times, 0);
    }

    Engine(Context c, Options opt, Listener l) {
        assets = c.getAssets();
        this.opt = opt;
        listener = l;
        thread.start();
        h = new Handler(thread.getLooper());
        h.post(this::readOptions);
    }

    // ---------- from the app ----------

    void surface(Surface s, int width, int height) { h.post(() -> attach(s, width, height)); }

    /** Waits until the drawing thread has let go of the surface, as Android asks. */
    void surfaceGone() {
        final Object lock = new Object();
        final boolean[] done = {false};
        h.post(() -> {
            detach();
            synchronized (lock) { done[0] = true; lock.notifyAll(); }
        });
        synchronized (lock) {
            long end = SystemClock.uptimeMillis() + 1500;
            while (!done[0] && SystemClock.uptimeMillis() < end) {
                try { lock.wait(200); } catch (InterruptedException e) { return; }
            }
        }
    }

    void optionsChanged() { h.post(this::readOptions); }

    void setDim(float to) { h.post(() -> dimTo = to); }

    /** 0: a new candle, 1: burnt down; below 0 it is not a timer and the candle stays new. A shorter candle is replaced while the room is dark. */
    void setBurn(float x) {
        h.post(() -> {
            if (leave || (burn > 0.02f && x < burn - 0.02f)) { leave = true; after = x; } else burn = x;
        });
    }

    /** The timer is over: the flame goes out, until the next candle. */
    void blowOut() { h.post(() -> out = true); }

    void setCover(Bitmap b, float[] colour) { h.post(() -> newCover(b, colour)); }

    void setText(Bitmap b) {
        h.post(() -> {
            if (win == EGL14.EGL_NO_SURFACE) { laterText = b; return; }
            glDeleteTextures(1, new int[]{text}, 0);
            text = bitmap(b, false);
            dirty = true;
        });
    }

    void setTrack(String id, boolean playing, long pos, long dur, float[][] bands, int band) {
        long now = SystemClock.elapsedRealtime();
        h.post(() -> {
            if (trackId != null && id != null && !id.equals(trackId)) { gust = 1; cue = true; }
            trackId = id;
            this.playing = playing;
            this.pos = pos;
            this.dur = Math.max(1, dur);
            this.at = now;
            if (!Arrays.deepEquals(this.bands, bands)) dirty = true;             // the silences between songs are drawn on the record
            this.bands = bands;
            this.band = band;
        });
    }

    /** The needle and the platter answer at once, before Spotify confirms. */
    void setPlaying(boolean play) {
        long now = SystemClock.elapsedRealtime();
        h.post(() -> {
            if (play == playing) return;
            if (playing) pos += now - at;
            at = now;
            playing = play;
        });
    }

    /** Of the television: 60 or 50 a second. */
    void setRefresh(float hz) { h.post(() -> refresh = hz); }

    float fps() { return fps; }

    void quit() {
        h.post(() -> { detach(); release(); });
        thread.quitSafely();
    }

    // ---------- EGL ----------

    private void attach(Surface s, int width, int height) {
        try {
            if (ctx == null) context();
            if (win != EGL14.EGL_NO_SURFACE) {
                if (width == W && height == H) return;
                detach();
            }
            win = EGL14.eglCreateWindowSurface(dpy, config, s, new int[]{EGL14.EGL_NONE}, 0);
            if (!EGL14.eglMakeCurrent(dpy, win, win, ctx)) throw new IllegalStateException("eglMakeCurrent " + EGL14.eglGetError());
            W = width;
            H = height;
            if (pGlow == null) load();
            if (laterCover != null) { newCover(laterCover, laterColour); laterCover = null; }
            if (laterText != null) { glDeleteTextures(1, new int[]{text}, 0); text = bitmap(laterText, false); laterText = null; dirty = true; }
            running = true;
            lastNs = 0;
            slowFor = countedFor = counted = 0;
            Choreographer.getInstance().postFrameCallback(this);
        } catch (Exception e) {
            Log.e(TAG, "cannot draw", e);
        }
    }

    private void detach() {
        running = false;
        Choreographer.getInstance().removeFrameCallback(this);
        if (dpy == null || win == EGL14.EGL_NO_SURFACE) return;
        EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
        EGL14.eglDestroySurface(dpy, win);
        win = EGL14.EGL_NO_SURFACE;
    }

    private void release() {
        if (ctx != null) EGL14.eglDestroyContext(dpy, ctx);
        if (dpy != null) EGL14.eglTerminate(dpy);
        ctx = null;
        dpy = null;
    }

    private void context() {
        dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] ver = new int[2], n = new int[1];
        EGL14.eglInitialize(dpy, ver, 0, ver, 1);
        EGLConfig[] cs = new EGLConfig[1];
        for (int samples : new int[]{4, 2, 0}) {
            int[] a = {EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_DEPTH_SIZE, 16,
                    EGL14.EGL_RENDERABLE_TYPE, 0x40, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                    EGL14.EGL_SAMPLE_BUFFERS, samples > 0 ? 1 : 0, EGL14.EGL_SAMPLES, samples, EGL14.EGL_NONE};
            if (EGL14.eglChooseConfig(dpy, a, 0, cs, 0, 1, n, 0) && n[0] > 0) break;
        }
        if (cs[0] == null) throw new IllegalStateException("no OpenGL ES 3 config");
        config = cs[0];
        ctx = EGL14.eglCreateContext(dpy, config, EGL14.EGL_NO_CONTEXT, new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE}, 0);
        if (ctx == null || ctx == EGL14.EGL_NO_CONTEXT) throw new IllegalStateException("no OpenGL ES 3 context");
    }

    // ---------- loading ----------

    private void load() throws Exception {
        Log.i(TAG, "GPU " + glGetString(GL_RENDERER) + ", " + glGetString(GL_VERSION) + ", ASTC " + String.valueOf(glGetString(GL_EXTENSIONS)).contains("astc_ldr"));
        pFilm = new Prog("quad", "film");
        pFlick = new Prog("quad", "shadow", "CANDLE");
        pShadow = new Prog("quad", "shadow");
        pStill = new Prog("quad", "still");
        pStillSky = new Prog("quad", "still", "SKY");
        pCompose = new Prog("quad", "compose");
        pWeather = new Prog("quad", "compose", "SKY");
        pEnv = new Prog("quad", "env");
        pArm = new Prog("arm", "arm");
        pFlame = new Prog("flame", "flame");
        pGlow = new Prog("flame", "glow");
        pPaper = new Prog("quad", "still", "SKY", "PAPER");
        pSleeve = new Prog("sleeve", "compose", "SLEEVE");
        int[] a = new int[2];
        glGenVertexArrays(2, a, 0);
        emptyVao = a[0];
        armVao = a[1];
        ByteBuffer b = direct(read("arm.bin"));
        int nv = b.getInt(0), ni = b.getInt(4);
        int[] vb = new int[2];
        glGenBuffers(2, vb, 0);
        glBindVertexArray(armVao);
        glBindBuffer(GL_ARRAY_BUFFER, vb[0]);
        b.position(8);
        glBufferData(GL_ARRAY_BUFFER, nv * 28, b, GL_STATIC_DRAW);
        int[][] at = {{0, 3, 0}, {1, 3, 12}, {2, 1, 24}};
        for (int[] x : at) {
            glEnableVertexAttribArray(x[0]);
            glVertexAttribPointer(x[0], x[1], GL_FLOAT, false, 28, x[2]);
        }
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, vb[1]);
        b.position(8 + nv * 28);
        glBufferData(GL_ELEMENT_ARRAY_BUFFER, ni * 2, b, GL_STATIC_DRAW);
        armCount = ni;
        glBindVertexArray(0);
        white = pixel(0xffffffff);
        text = pixel(0xff000000);
        black = pixel(0xff000000);                       // no light to add
        same = pixel(0x72727272);                        // no change of the other lights
        cover = sCover = shownCover = white;
        paper = new Target(192, 192, GL_RGB10_A2, GL_RGB10_A2, GL_RGB10_A2);
        skyTex = pattern("sky.png");
        rainTex = pattern("rain.png");
        env = new Target(64, 256, GL_RGB10_A2);
        flick = new Target(512, 288, GL_RGB10_A2);
        shadow = new Target(1024, 576, GL_RGBA8);
        // the film response, a cube of colours; the sheen of the turning vinyl; the grain
        int[] id = new int[1];
        glGenTextures(1, id, 0);
        lut = id[0];
        glBindTexture(GL_TEXTURE_3D, lut);
        glTexStorage3D(GL_TEXTURE_3D, 1, GL_RGB10_A2, 32, 32, 32);
        glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_WRAP_R, GL_CLAMP_TO_EDGE);
        glGenFramebuffers(1, id, 0);
        lutFbo = id[0];
        lutContrast = 0;
        final int N = 128;
        byte[] shine = new byte[N * N], grain = new byte[N * N];
        for (int i = 0; i < N * N; i++) {
            double x = (i % N + 0.5) / N * 2 - 1, y = (i / N + 0.5) / N * 2 - 1, an = Math.atan2(y, x), ra = Math.hypot(x, y) * 0.1505;
            shine[i] = (byte) Math.round((0.2 + 0.10 * Math.sin(an + ra * 9) + 0.05 * Math.sin(an * 3 - ra * 60) + 0.035 * Math.sin(an * 7 + ra * 140)) / 0.4 * 255);
            grain[i] = (byte) Math.round((Math.random() + Math.random()) / 2 * 255);
        }
        sheen = grey(N, shine, false);
        noise = grey(N, grain, true);
        wanted = opt.get("view");
        v = new View(wanted);
        dirty = true;
    }

    private Bitmap laterCover, laterText;
    private float[] laterColour;

    private void newCover(Bitmap b, float[] colour) {
        if (win == EGL14.EGL_NO_SURFACE) { laterCover = b; laterColour = colour; return; }
        if (b == null) return;
        int t = bitmap(b, true);
        System.arraycopy(colour, 0, album, 0, 3);
        // the first cover is there at once; the next ones slide in front of the last. Skipping songs in a hurry only shows the last one asked for
        if (!hasCover || fade < 0.05f || !wanted.equals(v.name)) {
            settle();
            drop(cover);
            cover = t;
            hasCover = dirty = true;
        } else if (arriving != 0) {
            drop(waiting);
            waiting = t;
        } else send(t);
    }

    /** What the weather does to the light: an image that repeats. */
    private int pattern(String name) throws Exception {
        byte[] b = read(name);
        BitmapFactory.Options raw = new BitmapFactory.Options();
        raw.inPremultiplied = false;
        int t = bitmap(BitmapFactory.decodeByteArray(b, 0, b.length, raw), false);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_REPEAT);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_REPEAT);
        return t;
    }

    private void drop(int t) { if (t != 0 && t != white) glDeleteTextures(1, new int[]{t}, 0); }

    private void send(int t) {
        arriving = t;
        waiting = covered = 0;
        slideT = 0;
        slideX = -FAR;
        slideLeft = 1;
    }

    /** The sleeve on its way is in its place at once. */
    private void settle() {
        if (arriving == 0) return;
        if (cover != arriving) { drop(cover); cover = arriving; }
        drop(covered);
        if (waiting != 0) { drop(cover); cover = waiting; }
        arriving = waiting = covered = 0;
        dirty = true;
    }

    private void stepSlide(float dt) {
        if (arriving == 0) return;
        float x = slideX;
        slideT = Math.min(1, slideT + dt / SLIDE * (waiting != 0 ? 2.5f : 1));
        slideX = -FAR * (float) Math.pow(1 - slideT, 2.6);                       // in fast, down gently
        slideY = -0.030f * (float) Math.pow(1 - slideT, 1.4);
        slideV = slideX - x;
        if (slideT < 1) return;
        if (cover != arriving) { covered = cover; cover = arriving; stale = true; }
        if (shownCover != cover) return;                 // now it becomes part of the room: the one on top waits for that, then fades away
        drop(covered);
        covered = 0;
        slideLeft -= dt / 0.25f;
        if (waiting != 0) send(waiting); else if (slideLeft <= 0) arriving = 0;
    }

    // ---------- the candle burning down ----------

    /** The candle at the two heights around the one of now. */
    private final class Wax {
        final int a, base;
        final int[] move = new int[2], wax = new int[2], add = new int[2], ratio = new int[2], probe = new int[2];

        Wax(int a, Wax old) throws Exception {
            this.a = a;
            String n = v.name + "-burn-";
            base = old != null ? old.base : astc(n + "base.astc");
            for (int i = 0; i < 2; i++) {
                int k = a + i;
                if (i == 0 && old != null && old.a + 1 == a) {      // the lower one becomes the upper one
                    move[0] = old.move[1]; wax[0] = old.wax[1]; add[0] = old.add[1]; ratio[0] = old.ratio[1]; probe[0] = old.probe[1];
                    old.move[1] = old.wax[1] = old.add[1] = old.ratio[1] = old.probe[1] = 0;
                    continue;
                }
                move[i] = astc(n + "move" + k + ".astc");
                wax[i] = astc(n + "wax" + k + ".astc");
                add[i] = k == 0 ? black : astc(n + "add" + k + ".astc");
                ratio[i] = k == 0 ? same : astc(n + "ratio" + k + ".astc");
                probe[i] = newTexture(true, false);
                glTexImage2D(GL_TEXTURE_2D, 0, GL_RGB9_E5, 64, 128, 0, GL_RGB, GL_UNSIGNED_INT_5_9_9_9_REV, direct(read(n + "probe" + k + ".bin")));
            }
            if (old != null) old.free(false);
        }

        void free(boolean all) {
            for (int i = 0; i < 2; i++) {
                glDeleteTextures(3, new int[]{move[i], wax[i], probe[i]}, 0);
                if (add[i] != black) glDeleteTextures(2, new int[]{add[i], ratio[i]}, 0);
            }
            if (all) glDeleteTextures(1, new int[]{base}, 0);
        }
    }

    private void freeWax() {
        if (wax != null) { wax.free(true); wax = null; dirty = true; }
        burnt = -9;
    }

    private void rimAt(float z, float[] o) {
        float[] m = v.vp;
        float n = (float) Math.sqrt(m[0] * m[0] + m[4] * m[4] + m[8] * m[8]), r = v.waxR / n;
        onPlate(v.waxAt[0], v.waxAt[1], z, q0);
        onPlate(v.waxAt[0] + m[0] * r, v.waxAt[1] + m[4] * r, z + m[8] * r, q1);
        o[0] = q0[0];
        o[1] = q0[1];
        o[2] = (float) Math.hypot(q1[0] - q0[0], q1[1] - q0[1]);
    }

    /** Where the rim is, and how to bring the baked ones there. */
    private void stepWax() throws Exception {
        if (burn < 0 || v.heights == null) { if (wax != null) freeWax(); return; }
        float[] H = v.heights;
        waxH = mix(H[0], H[H.length - 1], burn);
        int a = 0;
        while (a < H.length - 2 && waxH < H[a + 1]) a++;
        if (wax == null || wax.a != a) { wax = new Wax(a, wax); stale = true; }
        waxF = clamp((H[a] - waxH) / (H[a] - H[a + 1]), 0, 1);
        flameZ = mix(v.flameZ[a], v.flameZ[a + 1], waxF);
        rimAt(H[a], rimA);
        rimAt(H[a + 1], rimB);
        rimAt(waxH, rim);
        onPlate(v.waxAt[0], v.waxAt[1], 0, foot);
        float ux = rim[0] - foot[0], uy = rim[1] - foot[1], len = ux * ux + uy * uy;
        waxLow = 1;
        for (int i = 0; i < 16; i++) {
            onPlate(v.waxAt[0] + cos(i * Math.PI / 8) * v.waxR, v.waxAt[1] + sin(i * Math.PI / 8) * v.waxR, waxH - 0.004f, q0);
            waxLow = Math.min(waxLow, ((q0[0] - foot[0]) * ux + (q0[1] - foot[1]) * uy) / len);
        }
        if (Math.abs(burn - burnt) > 0.0016f) { burnt = burn; slowly = true; }     // a fifth of a millimetre
    }

    /** The candle over the still light, inside a part of it. */
    private void waxLight(Target t, int x, int y, int w, int h) throws Exception {
        if (wax == null) return;
        float[] b = v.waxBox;
        int x0 = Math.max(x, (int) (b[0] * t.w)), y0 = Math.max(y, (int) (b[1] * t.h)), x1 = Math.min(x + w, (int) Math.ceil((b[0] + b[2]) * t.w)), y1 = Math.min(y + h, (int) Math.ceil((b[1] + b[3]) * t.h));
        if (x1 <= x0 || y1 <= y0) return;
        if (skyType != 0 && pBurnSky == null) pBurnSky = new Prog("quad", "burn", "SKY");
        if (skyType == 0 && pBurn == null) pBurn = new Prog("quad", "burn");
        glEnable(GL_SCISSOR_TEST);
        glScissor(x0, y0, x1 - x0, y1 - y0);
        glEnable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        glColorMask(true, true, true, false);
        (skyType != 0 ? pBurnSky : pBurn).use().tex("uBase", wax.base).tex("uWaxA", wax.wax[0]).tex("uWaxB", wax.wax[1]).tex("uMove", wax.move[0]).tex("uMoveB", wax.move[1])
                .tex("uAddA", wax.add[0]).tex("uAddB", wax.add[1]).tex("uRatioA", wax.ratio[0]).tex("uRatioB", wax.ratio[1]).tex("uShadow", shadow.tex[0])
                .v4("uStood", b).v4("uBaseT", v.baseT).v4("uWaxT", v.waxT).v3("uTop", rim).v3("uTopA", rimA).v3("uTopB", rimB).f("uFoot", foot[0], foot[1], waxLow).f("uBurn", 1, waxF)
                .f("uK", v.k[1], v.k[2], v.k[3], v.k[4]).f("uKc", v.k[CANDLE]).f("uSk", SK).v3("uLampC", sLamp).v3("uWindowC", sWindow).v3("uWashC", sWash).v3("uSpotC", sSpot)
                .v3("uPlinth", plinth).v3("uWallC", wall).v3("uWax", waxC).v3("uDesk", desk).v3("uMetal", metal).quadTo(t);
        glColorMask(true, true, true, true);
        glDisable(GL_BLEND);
        glDisable(GL_SCISSOR_TEST);
    }

    private void readOptions() {
        candleN = opt.num("candle");
        flickerN = opt.num("flicker");
        spotN = opt.num("spot");
        washN = opt.num("wash");
        lampN = opt.num("lamp");
        windowN = opt.num("window");
        brightnessN = opt.num("brightness");
        weather = opt.get("weather");
        windowColor = opt.get("windowColor");
        washColor = opt.get("washColor");
        plinth = opt.tint("plinth", opt.get("plinth"));
        metal = opt.tint("metal", opt.get("metal"));
        wall = opt.tint("wall", opt.get("wall"));
        desk = opt.tint("desk", opt.get("desk"));
        waxC = opt.tint("wax", opt.get("wax"));
        film0 = opt.film(opt.get("film"));
        bw = "bw".equals(opt.get("film"));
        oled = "on".equals(opt.get("oled"));
        wallText = "wall".equals(opt.get("text")) || "wall".equals(opt.get("clock"));
        fast = "60".equals(opt.get("fps"));
        String s = opt.get("speed");
        rpm = s.equals("45") ? 45 : s.equals("slow") ? 10 : 33.333f;
        String view = opt.get("view");
        if (!view.equals(wanted) && v != null) { wanted = view; fadeTo = 0; }        // fades out, then loads
        dirty = true;
    }

    private byte[] read(String name) throws Exception {
        try (InputStream in = assets.open(name, AssetManager.ACCESS_STREAMING)) {
            ByteArrayOutputStream o = new ByteArrayOutputStream(Math.max(8192, in.available()));
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
            return o.toByteArray();
        }
    }

    private static ByteBuffer direct(byte[] a) {
        ByteBuffer b = ByteBuffer.allocateDirect(a.length).order(ByteOrder.nativeOrder());
        b.put(a).position(0);
        return b;
    }

    private static int newTexture(boolean repeat, boolean mip) {
        int[] t = new int[1];
        glGenTextures(1, t, 0);
        glBindTexture(GL_TEXTURE_2D, t[0]);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, mip ? GL_LINEAR_MIPMAP_LINEAR : GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, repeat ? GL_REPEAT : GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        return t[0];
    }

    private static int pixel(int argb) {
        int t = newTexture(false, false);
        ByteBuffer b = direct(new byte[]{(byte) (argb >> 16), (byte) (argb >> 8), (byte) argb, (byte) (argb >> 24)});
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 1, 1, 0, GL_RGBA, GL_UNSIGNED_BYTE, b);
        return t;
    }

    private static int grey(int n, byte[] a, boolean grain) {
        int t = newTexture(grain, false);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_R8, n, n, 0, GL_RED, GL_UNSIGNED_BYTE, direct(a));
        glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
        if (grain) {
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_REPEAT);
        }
        return t;
    }

    private static int bitmap(Bitmap b, boolean srgb) {
        int t = newTexture(false, true);
        Bitmap c = b.getConfig() == Bitmap.Config.ARGB_8888 ? b : b.copy(Bitmap.Config.ARGB_8888, false);
        ByteBuffer p = ByteBuffer.allocateDirect(c.getByteCount()).order(ByteOrder.nativeOrder());
        c.copyPixelsToBuffer(p);
        p.position(0);
        glPixelStorei(GL_UNPACK_ROW_LENGTH, c.getRowBytes() / 4);
        glTexImage2D(GL_TEXTURE_2D, 0, srgb ? GL_SRGB8_ALPHA8 : GL_RGBA8, c.getWidth(), c.getHeight(), 0, GL_RGBA, GL_UNSIGNED_BYTE, p);
        glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
        glGenerateMipmap(GL_TEXTURE_2D);
        return t;
    }

    /** An .astc file: 16 bytes that say block and image size, then the blocks. */
    private int astc(String name) throws Exception {
        byte[] a = read(name);
        int bx = a[4], iw = (a[7] & 255) | (a[8] & 255) << 8 | (a[9] & 255) << 16, ih = (a[10] & 255) | (a[11] & 255) << 8 | (a[12] & 255) << 16;
        int fmt = bx == 4 ? 0x93B0 : bx == 5 ? 0x93B2 : bx == 6 ? 0x93B4 : 0x93B7;
        int t = newTexture(false, false);
        ByteBuffer b = direct(a);
        b.position(16);
        glCompressedTexImage2D(GL_TEXTURE_2D, 0, fmt, iw, ih, 0, a.length - 16, b);
        int e = glGetError();
        if (e != 0) Log.e(TAG, name + ": GL error " + e);
        return t;
    }

    /** One view of the room: its images, its camera, its key points. */
    private final class View {
        final String name;
        final int[] tex = new int[PLATES.length], probe = new int[PROBES.length];
        final float[] vp, eye, spindle, pivot, tip, lamp, spot, flameBase, k = new float[5];
        final float[][] flames;
        final float armLen, pivotDist, pivotDeg, restDeg, deckZ, recordR, labelR, out, in, fstop, focus, lens;
        final float[] disc, deck, wallM, textM, coverM, place, sun, skyWall, skyDeck;
        final float[] waxBox, baseT, waxT, heights, waxAt, flameZ;          // of a candle that burns down
        final float waxR;
        final int pw, ph;

        View(String name) throws Exception {
            long t0 = SystemClock.elapsedRealtime();
            this.name = name;
            JSONObject j = new JSONObject(new String(read(name + "-view.json"), "UTF-8"));
            vp = arr(j.getJSONArray("viewProj"));
            eye = arr(j.getJSONArray("eye"));
            spindle = arr(j.getJSONArray("spindle"));
            pivot = arr(j.getJSONArray("pivot"));
            tip = arr(j.getJSONArray("tip"));
            lamp = arr(j.getJSONArray("lamp"));
            spot = arr(j.getJSONArray("spot"));
            flameBase = arr(j.getJSONArray("flameBase"));
            JSONArray f = j.getJSONArray("flames");
            flames = new float[][]{arr(f.getJSONArray(0)), arr(f.getJSONArray(1)), arr(f.getJSONArray(2))};
            JSONObject kk = j.getJSONObject("k");
            k[CANDLE] = (float) kk.getDouble("candle");
            for (int i = 0; i < 4; i++) k[i + 1] = (float) kk.getDouble(LAMPS[i]);
            armLen = num(j, "armLen");
            pivotDist = num(j, "pivotDist");
            pivotDeg = num(j, "pivotDeg");
            restDeg = num(j, "restDeg");
            deckZ = num(j, "deckZ");
            recordR = num(j, "recordR");
            labelR = num(j, "labelR");
            out = num(j, "grooveOut");
            in = num(j, "grooveIn");
            fstop = num(j, "fstop");
            focus = num(j, "focus");
            lens = num(j, "lens");
            float[] X = {1, 0, 0}, Y = {0, 1, 0}, Z = {0, 0, 1};
            disc = plane(vp, new float[]{0, 0, spindle[2]}, X, Y);
            deck = plane(vp, new float[]{0, 0, deckZ}, X, Y);
            wallM = plane(vp, new float[]{0, WALL_Y, 0}, X, Z);
            // the pane of the window, seen along the light: x to the side, y down
            float[] sd = name.equals("top") ? new float[]{0.55f, 0.30f, -0.62f} : new float[]{0.66f, 0.62f, -0.42f};
            float dn = (float) Math.sqrt(sd[0] * sd[0] + sd[1] * sd[1] + sd[2] * sd[2]);
            for (int i = 0; i < 3; i++) sd[i] /= dn;
            sun = sd;
            float dh = (float) Math.hypot(sd[0], sd[1]);
            float[] s = {sd[1] / dh, -sd[0] / dh, 0}, u = {sd[1] * s[2] - sd[2] * s[1], sd[2] * s[0] - sd[0] * s[2], sd[0] * s[1] - sd[1] * s[0]};
            if (u[2] > 0) for (int i = 0; i < 3; i++) u[i] = -u[i];
            skyDeck = mul3(new float[]{s[0], u[0], 0, s[1], u[1], 0, s[2] * deckZ, u[2] * deckZ, 1}, deck);
            skyWall = name.equals("top") ? skyDeck : mul3(new float[]{s[0], u[0], 0, s[2], u[2], 0, s[1] * WALL_Y, u[1] * WALL_Y, 1}, wallM);         // from above, the sleeve lies on the desk
            textM = plane(vp, new float[]{-0.185f, WALL_Y, 0.400f}, new float[]{0.60f, 0, 0}, new float[]{0, 0, -0.225f});
            JSONArray cv = j.optJSONArray("cover");
            if (cv != null) {
                float[] a = arr(cv.getJSONArray(0)), b = arr(cv.getJSONArray(1)), d = arr(cv.getJSONArray(3));
                float[] U = {b[0] - a[0], b[1] - a[1], b[2] - a[2]}, V = {d[0] - a[0], d[1] - a[1], d[2] - a[2]};
                coverM = plane(vp, a, U, V);
                place = new float[9];
                double[] p = onto(vp, a, U, V);
                for (int i = 0; i < 9; i++) place[i] = (float) p[i];
            } else coverM = place = null;
            JSONObject c = j.optJSONObject("burn");
            waxBox = c == null ? null : arr(c.getJSONArray("box"));
            baseT = c == null ? null : arr(c.getJSONArray("base"));
            waxT = c == null ? null : arr(c.getJSONArray("wax"));
            heights = c == null ? null : arr(c.getJSONArray("heights"));
            waxAt = c == null ? null : arr(c.getJSONArray("at"));
            flameZ = c == null ? null : arr(c.getJSONArray("flame"));
            waxR = c == null ? 0 : num(c, "radius");
            for (int i = 0; i < PLATES.length; i++) tex[i] = astc(name + "-" + PLATES[i] + ".astc");
            for (int i = 0; i < PROBES.length; i++) {
                probe[i] = newTexture(true, false);
                glTexImage2D(GL_TEXTURE_2D, 0, GL_RGB9_E5, 128, 256, 0, GL_RGB, GL_UNSIGNED_INT_5_9_9_9_REV, direct(read(name + "-probe-" + PROBES[i] + ".bin")));
            }
            JSONArray sz = j.getJSONArray("size");
            pw = sz.getInt(0);
            ph = sz.getInt(1);
            Log.i(TAG, "view " + name + " in " + (SystemClock.elapsedRealtime() - t0) + " ms");
        }

        int plate(int i) { return tex[i]; }

        void free() {
            glDeleteTextures(tex.length, tex, 0);
            glDeleteTextures(probe.length, probe, 0);
        }
    }

    private static float num(JSONObject j, String k) { return (float) j.optDouble(k, 0); }

    private static float[] arr(JSONArray a) throws Exception {
        float[] f = new float[a.length()];
        for (int i = 0; i < f.length; i++) f[i] = (float) a.getDouble(i);
        return f;
    }

    private static final class Target {
        final int w, h;
        final int[] tex;
        final int fbo;

        Target(int w, int h, int... fmts) {
            this.w = w;
            this.h = h;
            tex = new int[fmts.length];
            int[] f = new int[1], bufs = new int[fmts.length];
            for (int i = 0; i < fmts.length; i++) {
                tex[i] = newTexture(false, false);
                glTexStorage2D(GL_TEXTURE_2D, 1, fmts[i], w, h);
                bufs[i] = GL_COLOR_ATTACHMENT0 + i;
            }
            glGenFramebuffers(1, f, 0);
            fbo = f[0];
            glBindFramebuffer(GL_FRAMEBUFFER, fbo);
            for (int i = 0; i < fmts.length; i++) glFramebufferTexture2D(GL_FRAMEBUFFER, bufs[i], GL_TEXTURE_2D, tex[i], 0);
            glDrawBuffers(bufs.length, bufs, 0);
            int s = glCheckFramebufferStatus(GL_FRAMEBUFFER);
            if (s != GL_FRAMEBUFFER_COMPLETE) Log.e(TAG, "framebuffer " + s);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
        }

        void free() {
            glDeleteTextures(tex.length, tex, 0);
            glDeleteFramebuffers(1, new int[]{fbo}, 0);
        }
    }

    /** A program and its uniforms, by name. */
    private final class Prog {
        final int id;
        final Map<String, Integer> loc = new HashMap<>();
        int unit;

        Prog(String vs, String fs, String... defines) throws Exception {
            id = glCreateProgram();
            glAttachShader(id, shader(GL_VERTEX_SHADER, vs + ".vert", defines));
            glAttachShader(id, shader(GL_FRAGMENT_SHADER, fs + ".frag", defines));
            glLinkProgram(id);
            int[] ok = new int[1];
            glGetProgramiv(id, GL_LINK_STATUS, ok, 0);
            if (ok[0] == 0) throw new IllegalStateException(fs + ": " + glGetProgramInfoLog(id));
        }

        private int shader(int type, String file, String[] defines) throws Exception {
            int s = glCreateShader(type);
            String src = new String(read(file), "UTF-8");
            for (String d : defines) src = src.replaceFirst("\n", "\n#define " + d + "\n");         // after #version, which must come first
            glShaderSource(s, src);
            glCompileShader(s);
            int[] ok = new int[1];
            glGetShaderiv(s, GL_COMPILE_STATUS, ok, 0);
            if (ok[0] == 0) throw new IllegalStateException(file + ": " + glGetShaderInfoLog(s));
            return s;
        }

        Prog use() { glUseProgram(id); unit = 0; return this; }

        int at(String n) {
            Integer i = loc.get(n);
            if (i == null) { i = glGetUniformLocation(id, n); loc.put(n, i); }
            return i;
        }

        Prog tex(String n, int t) {
            glActiveTexture(GL_TEXTURE0 + unit);
            glBindTexture(GL_TEXTURE_2D, t);
            glUniform1i(at(n), unit++);
            return this;
        }

        Prog cube(int t) {
            glActiveTexture(GL_TEXTURE0 + unit);
            glBindTexture(GL_TEXTURE_3D, t);
            glUniform1i(at("uLut"), unit++);
            return this;
        }

        Prog f(String n, float a) { glUniform1f(at(n), a); return this; }
        Prog f(String n, float a, float b) { glUniform2f(at(n), a, b); return this; }
        Prog f(String n, float a, float b, float c) { glUniform3f(at(n), a, b, c); return this; }
        Prog f(String n, float a, float b, float c, float d) { glUniform4f(at(n), a, b, c, d); return this; }
        Prog v1(String n, float[] a) { glUniform1fv(at(n), a.length, a, 0); return this; }
        Prog v3(String n, float[] a) { glUniform3fv(at(n), a.length / 3, a, 0); return this; }
        Prog v4(String n, float[] a) { glUniform4fv(at(n), a.length / 4, a, 0); return this; }
        Prog m3(String n, float[] a) { glUniformMatrix3fv(at(n), 1, false, a, 0); return this; }
        Prog m4(String n, float[] a) { glUniformMatrix4fv(at(n), 1, false, a, 0); return this; }
        void quadTo(Target t) { glBindFramebuffer(GL_FRAMEBUFFER, t.fbo); glViewport(0, 0, t.w, t.h); f("uCrop", 1, 1, 0, 0).f("uFlip", -1); glDrawArrays(GL_TRIANGLES, 0, 3); }
    }

    // ---------- small maths, column-major ----------

    private static final float[] IDENTITY = {1, 0, 0, 0, 1, 0, 0, 0, 1};

    /** Matrix from the coordinates (s, t) of the plane O + s*U + t*V to plate uv. */
    private static double[] onto(float[] m, float[] O, float[] U, float[] V) {
        double[] a = new double[9];
        float[][] p = {U, V, O};
        for (int i = 0; i < 3; i++) {
            float[] q = p[i];
            float w = i == 2 ? 1 : 0;
            double x = m[0] * q[0] + m[4] * q[1] + m[8] * q[2] + m[12] * w, y = m[1] * q[0] + m[5] * q[1] + m[9] * q[2] + m[13] * w,
                    z = m[3] * q[0] + m[7] * q[1] + m[11] * q[2] + m[15] * w;
            a[i * 3] = 0.5 * x + 0.5 * z;
            a[i * 3 + 1] = -0.5 * y + 0.5 * z;
            a[i * 3 + 2] = z;
        }
        return a;
    }

    /** And back: from plate uv to (s, t). */
    private static float[] plane(float[] m, float[] O, float[] U, float[] V) {
        double[] a = onto(m, O, U, V);
        double A = a[4] * a[8] - a[5] * a[7], B = a[5] * a[6] - a[3] * a[8], C = a[3] * a[7] - a[4] * a[6], D = 1 / (a[0] * A + a[1] * B + a[2] * C);
        return new float[]{(float) (A * D), (float) ((a[2] * a[7] - a[1] * a[8]) * D), (float) ((a[1] * a[5] - a[2] * a[4]) * D),
                (float) (B * D), (float) ((a[0] * a[8] - a[2] * a[6]) * D), (float) ((a[2] * a[3] - a[0] * a[5]) * D),
                (float) (C * D), (float) ((a[1] * a[6] - a[0] * a[7]) * D), (float) ((a[0] * a[4] - a[1] * a[3]) * D)};
    }

    private static float[] mul3(float[] a, float[] b) {
        float[] o = new float[9];
        for (int c = 0; c < 3; c++) for (int r = 0; r < 3; r++) o[c * 3 + r] = a[r] * b[c * 3] + a[3 + r] * b[c * 3 + 1] + a[6 + r] * b[c * 3 + 2];
        return o;
    }

    private static float clamp(float x, float a, float b) { return Math.min(b, Math.max(a, x)); }
    private static float mix(float a, float b, float t) { return a + (b - a) * t; }
    private static float smooth(float a, float b, float x) { float t = clamp((x - a) / (b - a), 0, 1); return t * t * (3 - 2 * t); }
    private static float ease(float x, float to, float dt, float tau) { return to + (x - to) * (float) Math.exp(-dt / tau); }
    private static float sin(double a) { return (float) Math.sin(a); }
    private static float cos(double a) { return (float) Math.cos(a); }

    // ---------- things that move ----------

    private float frac() {
        long p = pos + (playing ? SystemClock.elapsedRealtime() - at : 0);
        return clamp((float) p / dur, 0, 1);
    }

    private float armFor(float r) {
        float L = v.armLen, D = v.pivotDist;
        return 180 + v.pivotDeg + (float) Math.toDegrees(Math.acos((L * L + D * D - r * r) / (2 * L * D)));
    }

    private boolean quick;                                  // the arm is on its way, not just following the groove

    private boolean stepArm(float dt) {
        float a = 0, b = 1;
        if (bands != null && band >= 0 && band < bands.length) { a = bands[band][0]; b = bands[band][1]; }
        float to = trackId == null ? v.restDeg : armFor(mix(v.out, v.in, mix(a, b, frac())));
        float d0 = armDeg, l0 = lift;
        // up, across, down: never drag the needle over the record
        if (!playing) {
            lift = ease(lift, trackId == null && Math.abs(to - armDeg) < 0.2f ? 0 : 1.6f, dt, 0.28f);
            if (lift > 1.2f || trackId == null) armDeg = ease(armDeg, to, dt, 0.9f);
        } else if (Math.abs(to - armDeg) > 0.35f || cue) {
            if (lift < 2.9f) lift = ease(lift, 3.6f, dt, 0.22f);
            else {
                lift = ease(lift, 3.6f, dt, 0.3f);
                armDeg += clamp((to - armDeg) * 2.2f, -26, 26) * dt;
                if (Math.abs(to - armDeg) < 0.3f) cue = false;
            }
        } else {
            armDeg = ease(armDeg, to, dt, 0.5f);
            lift = ease(lift, 0, dt, 0.42f);
            if (lift < 0.004f) lift = 0;
        }
        float by = Math.abs(armDeg - d0) + Math.abs(lift - l0);
        moved += by;
        quick = by > 0.3f * dt;
        if (moved > (quick ? 0.02f : 0.04f)) { moved = 0; return true; }
        return false;
    }

    private float wave(double s, double o) { return sin(time * s + o) * 0.5f + sin(time * s * 1.73 + o * 2.1) * 0.3f + sin(time * s * 3.1 + o * 0.7) * 0.2f; }

    private void stepFlame(float dt) {
        gust *= (float) Math.exp(-dt / 0.9f);
        float breath = Math.max(0, sin(time * 0.23 + 1.3) * sin(time * 0.11) - 0.35f) * 1.4f, k = flickerN / 5f * air * (0.30f + breath) + gust * 1.5f;
        float tx = wave(5.1f, 0.3f) * 0.75f * k + gust * 0.5f, ty = wave(4.3f, 2.0f) * 0.6f * k;
        int n = dt > 0.04f ? 3 : 1;                      // the spring stays stable at low frame rates
        for (int i = 0; i < n; i++) {
            float d = dt / n;
            fvx += ((tx - fx) * 90 - fvx * 9) * d;
            fvy += ((ty - fy) * 90 - fvy * 9) * d;
            fx += fvx * d;
            fy += fvy * d;
        }
        fh = clamp(0.42f + wave(3.7f, 4.0f) * 0.45f * k - (float) Math.hypot(fx, fy) * 0.3f, 0, 1);
        fb = clamp(1 + wave(9.0f, 1.0f) * 0.10f * k + wave(2.1f, 3.0f) * 0.07f * k - gust * 0.22f, 0.4f, 1.25f);
        // weights of the three baked positions: left, right, back and higher
        float c = clamp(fh * 0.8f + fy * 0.3f, 0, 1), a = (1 - c) * clamp(0.5f - fx * 0.5f, 0, 1);
        w[0] = a;
        w[1] = 1 - c - a;
        w[2] = c;
    }

    private static float stroke(double t) { return t < 0 ? 0 : (float) (Math.min(1, t / 0.03) * (Math.exp(-t / 0.10) + 0.22 * Math.exp(-t / 0.40))); }

    /** Changes of weather go through a moment of clear sky. Lightning is two strokes at most, far apart: gentle on the eyes. */
    private void stepSky(float dt) {
        int type = 0;
        float a = 1, l = 1, c = 0;
        boolean bolts = false;
        switch (weather) {
            case "rain": type = 1; l = 0.75f; a = 1.1f; c = 0.7f; break;
            case "storm": type = 1; l = 0.5f; a = 1.5f; c = 0.85f; bolts = true; break;
            case "wind": type = 3; a = 2.1f; break;
            case "snow": type = 2; l = 0.95f; a = 0.9f; c = 0.6f; break;
        }
        if (skyType != type) {
            skyW = Math.max(0, skyW - dt / 0.7f);
            if (skyW == 0) { skyType = type; dirty = true; }
        } else skyW = Math.min(1, skyW + dt / 1.2f);
        air = ease(air, a, dt, 0.8f);
        daylight = ease(daylight, l, dt, 0.8f);
        cold = ease(cold, c, dt, 0.8f);
        if (bolts) {
            if (time > boltNext) {
                float far = (float) Math.random();
                boltAt = time;
                boltPower = 1 - far * 0.7f;
                boltTwice = Math.random() < 0.6;
                boltNext = time + 9 + Math.random() * 24;
                listener.lightning(0.7f + far * 4.3f, boltPower);
            }
        } else boltNext = time + 4;
        double t = time - boltAt;
        flash = t < 3 ? boltPower * (stroke(t) + (boltTwice ? 0.55f * stroke(t - 0.45) : 0)) : 0;
    }

    private final float[] winC = new float[3];
    private long clockAt;

    private void windowLight() {
        if (!"clock".equals(windowColor)) { System.arraycopy(opt.tint("windowColor", windowColor), 0, winC, 0, 3); return; }
        long now = SystemClock.elapsedRealtime();
        if (clockAt != 0 && now - clockAt < 60_000) return;
        clockAt = now;
        dirty = true;
        Calendar c = Calendar.getInstance();
        float t = c.get(Calendar.HOUR_OF_DAY) + c.get(Calendar.MINUTE) / 60f;
        float[] hs = {0, 5.5f, 7, 9.5f, 16, 18.5f, 20.5f, 24};
        String[] ns = {"moon", "moon", "dawn", "day", "day", "sunset", "moon", "moon"};
        for (int i = 1; i < hs.length; i++) {
            if (t > hs[i]) continue;
            float[] A = opt.tint("windowColor", ns[i - 1]), B = opt.tint("windowColor", ns[i]);
            for (int j = 0; j < 3; j++) winC[j] = mix(A[j], B[j], (t - hs[i - 1]) / (hs[i] - hs[i - 1]));
            return;
        }
    }

    // ---------- the frame ----------

    @Override public void doFrame(long ns) {
        if (!running) return;
        Choreographer.getInstance().postFrameCallback(this);
        // by the clock and not one callback in two: a frame that takes long makes the next callback go missing
        double beat = 1e9 / refresh;
        if (ns - turnNs < (fast ? 0.5 : 1.5) * beat) return;
        turnNs = ns;
        if (dimTo == 0 && dim < 0.003f && wanted.equals(v.name)) {     // asleep: one black frame, then nothing to do
            if (!asleep) { glBindFramebuffer(GL_FRAMEBUFFER, 0); glClear(GL_COLOR_BUFFER_BIT); EGL14.eglSwapBuffers(dpy, win); }
            asleep = true;
            lastNs = 0;
            return;
        }
        asleep = false;
        float dt = lastNs == 0 ? 0.033f : (ns - lastNs) / 1e9f;
        lastNs = ns;
        try {
            draw(Math.min(dt, 0.1f));
            EGLExt.eglPresentationTimeANDROID(dpy, win, ns + (long) ((fast ? 1.5 : 3.5) * beat));      // always the same turns later, whether it was quick to draw or not
        } catch (Exception e) {
            Log.e(TAG, "frame", e);
            running = false;
            return;
        }
        EGL14.eglSwapBuffers(dpy, win);
        took(3);
        counted++;
        countedFor += dt;
        if (countedFor >= 2) {
            fps = counted / countedFor;
            report();
            slowFor = fps < refresh * (fast ? 1 : 0.5f) * 0.9f ? slowFor + countedFor : 0;
            counted = 0;
            countedFor = 0;
            if (slowFor >= 4) { slowFor = 0; listener.tooSlow(fps); }
        }
    }

    private final float[] M = new float[16], capA = new float[9], capB = new float[9], lights = new float[16], cCandle = new float[3], cLamp = new float[3],
            cWindow = new float[3], cWash = new float[3], cSpot = new float[3], probeC = new float[21], gaps = new float[16], box = new float[4], lastBox = {0, 0, 1, 1},
            sLamp = new float[3], sWindow = new float[3], sWash = new float[3], sSpot = new float[3], q0 = new float[2], q1 = new float[2], q2 = new float[2];
    private final float[] winNow = new float[3];
    private static final int PARTS = 4, MANY = 16;
    private int part = -1, strip = -1;                      // which part is being drawn: of the next still image, or of the shadows of the arm; -1 none
    private boolean armStale;
    private final float[] area = new float[4];
    private boolean stale, slowly;                          // lights are changing: draw it again; slowly: only the candle, burning down
    private int parts = PARTS, strips = 6;
    private boolean even;
    private static final float[] CAP_R = {0.0046f, 0.0085f, 0.0165f}, ONE = {1, 1, 1}, DARK = {0, 0, 0}, COLD = {0.62f, 0.86f, 1.18f}, BOLT = {0.80f, 0.92f, 1.15f};

    private void at(float x, float y, float z, float[] o, int i) {
        o[i] = M[0] * x + M[4] * y + M[8] * z + M[12];
        o[i + 1] = M[1] * x + M[5] * y + M[9] * z + M[13];
        o[i + 2] = M[2] * x + M[6] * y + M[10] * z + M[14];
    }

    private void colour(int i, float[] rgb, float[] o) { for (int j = 0; j < 3; j++) o[j] = rgb[j] * lit[i] * GAIN / v.k[i]; }

    private static float level(int n) { return (float) Math.pow(n / 7f, 1.7f); }

    private void draw(float dt) throws Exception {
        time += dt;
        if (fadeTo == 0 && fade <= 0.01f) {              // dark: change the images now
            glFinish();
            v.free();
            freeWax();
            v = new View(wanted);
            settle();
            fadeTo = 1;
            lastNs = 0;
            dirty = true;
        }
        if (leave && fade <= 0.01f) { leave = out = false; freeWax(); burn = after; }      // a new candle
        fade = clamp(fade + (fadeTo > 0 && !leave ? dt / 0.9f : -dt / 0.35f), 0, 1);
        dim = ease(dim, dimTo, dt, dimTo > dim ? 0.4f : 3f);

        goal[CANDLE] = out ? 0 : level(candleN);
        stepWax();
        stepSlide(dt);
        goal[LAMP] = level(lampN) * 1.5f;
        stepSky(dt);
        goal[WINDOW] = (weather.equals("clear") ? level(windowN) * 1.5f : Math.max(0.8f, level(windowN) * 1.5f)) * daylight;
        goal[WASH] = level(washN) * 1.1f;
        goal[SPOT] = level(spotN) * 1.25f;
        windowLight();
        boolean ch = false;
        for (int i = 0; i < 5; i++) {
            if (lit[i] == goal[i]) continue;
            float n = ease(lit[i], goal[i], dt, i == CANDLE ? 0.25f : 0.5f);
            lit[i] = Math.abs(n - goal[i]) > 0.002f ? n : goal[i];
            if (i != CANDLE && !(i == WINDOW && skyType != 0)) ch = true;          // with weather, the window is not in the still image
        }
        float[] wc = "album".equals(washColor) ? album : opt.tint("washColor", washColor);
        for (int i = 0; i < 3; i++) {
            if (wash[i] == wc[i]) continue;
            float n = ease(wash[i], wc[i], dt, 0.9f);
            wash[i] = Math.abs(n - wc[i]) > 0.003f ? n : wc[i];
            if (lit[WASH] > 0) ch = true;
        }
        stepFlame(dt);
        if (stepArm(dt)) armStale = true;
        if (ch) stale = true;
        spin = ease(spin, playing ? rpm * 6 : 0, dt, playing ? 0.8f : 1.3f);
        angle = (angle + spin * dt) % 360;
        boolean burning = lit[CANDLE] > 0.02f;
        if (wasLit && goal[CANDLE] == 0) smoke = 1;
        wasLit = goal[CANDLE] > 0;
        if (!burning) smoke *= (float) Math.exp(-dt / 2.6f);

        // the arm in space
        double a = Math.toRadians(armDeg), l = Math.toRadians(-lift), ra = Math.toRadians(angle);
        float ca = cos(a), sa = sin(a), cl = cos(l), sl = sin(l), wob = playing && lift < 0.25f ? sin(ra) * 0.00022f : 0;
        M[0] = ca * cl; M[1] = sa * cl; M[2] = -sl; M[3] = 0;
        M[4] = -sa; M[5] = ca; M[6] = 0; M[7] = 0;
        M[8] = ca * sl; M[9] = sa * sl; M[10] = cl; M[11] = 0;
        M[12] = v.pivot[0]; M[13] = v.pivot[1]; M[14] = v.pivot[2] + wob; M[15] = 1;
        at(-0.03f, 0, 0, capA, 0);
        at(v.tip[0] - 0.033f, 0.012f, -0.007f, capA, 3);
        at(-0.064f, 0, 0, capA, 6);
        at(v.armLen - 0.045f, 0, 0, capB, 0);
        at(v.tip[0] - 0.004f, 0.001f, -0.009f, capB, 3);
        at(-0.036f, 0, 0, capB, 6);
        boolean top = v.name.equals("top"), dark = v.name.equals("dark");
        float[] S = v.spindle;
        for (int i = 0; i < 3; i++) {
            lights[i] = v.flames[0][i] * w[0] + v.flames[1][i] * w[1] + v.flames[2][i] * w[2] + (i == 2 ? 0.016f + (wax != null ? waxH - v.heights[0] : 0) : 0);
            lights[4 + i] = v.lamp[i];
            lights[8 + i] = v.spot[i];
        }
        lights[3] = 0.013f;
        lights[7] = lit[LAMP] > 0 ? 0.075f : 0;
        lights[11] = lit[SPOT] > 0 ? 0.035f : 0;
        lights[12] = S[0] - v.sun[0] * 3;
        lights[13] = S[1] - v.sun[1] * 3;
        lights[14] = S[2] - v.sun[2] * 3;
        lights[15] = lit[WINDOW] > 0 ? 0.03f : 0;

        glDisable(GL_BLEND);
        glDisable(GL_DEPTH_TEST);
        glBindVertexArray(emptyVao);
        mark = System.nanoTime();
        glScissor(0, 0, 1, 1);
        drawLut();
        if (burning) shadows(true);
        took(0);
        colour(CANDLE, ONE, cCandle);
        colour(LAMP, ONE, cLamp);
        float wl = 0.2126f * winC[0] + 0.7152f * winC[1] + 0.0722f * winC[2];
        for (int i = 0; i < 3; i++) winNow[i] = mix(winC[i], COLD[i] * wl, cold);
        colour(WINDOW, winNow, cWindow);
        for (int i = 0; i < 3; i++) cWindow[i] += BOLT[i] * flash * 8 * GAIN / v.k[WINDOW];
        colour(WASH, wash, cWash);
        colour(SPOT, ONE, cSpot);
        // the still light is as large as the screen needs; the window has a place of its own when there is weather
        int sw = Math.min(v.pw, (int) Math.ceil(W / ZOOM)), sh = Math.min(v.ph, (int) Math.ceil(H / ZOOM)), layers = skyType != 0 ? 3 : 2;
        if (still == null || still.w != sw || still.h != sh || still.tex.length != layers) {
            if (still != null) { still.free(); back.free(); }
            still = layers == 3 ? new Target(sw, sh, GL_RGB10_A2, GL_RGB10_A2, GL_RGB10_A2) : new Target(sw, sh, GL_RGB10_A2, GL_RGB10_A2);
            back = layers == 3 ? new Target(sw, sh, GL_RGB10_A2, GL_RGB10_A2, GL_RGB10_A2) : new Target(sw, sh, GL_RGB10_A2, GL_RGB10_A2);
            dirty = true;
        }
        if (dirty) {                                     // something new to see: all of it now
            keepLights();
            shadows(false);
            stillLight(still);
            waxLight(still, 0, 0, sw, sh);
            shownCover = sCover;
            part = strip = -1;
            stale = slowly = armStale = false;
            dirty = false;
            took(1);
        } else if (part < 0 && slowly && !stale) {       // the shadows have a frame of their own
            part = 0;
            parts = MANY;
            strip = -1;
            slowly = armStale = false;
            keepLights();
            shadows(false);
            took(1);
        } else if (stale || part >= 0) {                 // a slow change of light: a part each frame, shown when whole
            if (part < 0) { part = 0; parts = PARTS; strip = -1; stale = slowly = armStale = false; keepLights(); shadows(false); }
            glEnable(GL_SCISSOR_TEST);
            int y0 = sh * part / parts;
            glScissor(0, y0, sw, sh * (part + 1) / parts - y0);
            stillLight(back);
            waxLight(back, 0, y0, sw, sh * (part + 1) / parts - y0);
            glDisable(GL_SCISSOR_TEST);
            if (++part == parts) { Target t = still; still = back; back = t; part = -1; shownCover = sCover; }
            took(1);
        } else if (armStale || strip >= 0) {             // only the shadows of the arm: around it, a strip each frame
            if (strip < 0) {
                strip = 0;
                strips = quick ? 6 : 14;
                armStale = false;
                System.arraycopy(box, 0, lastBox, 0, 4);
                shadowBox(1, 3, box);
                for (int i = 0; i < 2; i++) {
                    area[i] = clamp(Math.min(box[i], lastBox[i]), 0, 1);
                    area[i + 2] = clamp(Math.max(box[i + 2], lastBox[i + 2]), 0, 1);
                }
                glEnable(GL_SCISSOR_TEST);
                cut(shadow, area[0], area[1], area[2], area[3]);
                shadows(false);
            } else {
                glEnable(GL_SCISSOR_TEST);
                float d = (area[2] - area[0]) / strips;
                cut(still, area[0] + d * strip, area[1], area[0] + d * (strip + 1), area[3]);
                stillLight(still);
                waxLight(still, clip[0], clip[1], clip[2], clip[3]);
                if (++strip == strips) strip = -1;
            }
            glDisable(GL_SCISSOR_TEST);
            took(1);
        }
        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < 3; j++) probeC[i * 3 + j] = cCandle[j] * fb * (wax == null ? w[i] : i == 0 ? 1 - waxF : i == 1 ? waxF : 0);
            probeC[9 + i] = cLamp[i];
            probeC[12 + i] = cWindow[i];
            probeC[15 + i] = cWash[i];
            probeC[18 + i] = cSpot[i];
        }
        even = !even;
        boolean both = dt > 0.05f || fast;               // slow things take turns: what the arm mirrors in one frame, the rain in the next
        if (even || both || pane == null) {
            pEnv.use();
            for (int i = 0; i < 7; i++) pEnv.tex(UP[i], wax != null && i < 2 ? wax.probe[i] : v.probe[i]);
            pEnv.v3("uC", probeC).f("uEk", EK).quadTo(env);
        }
        if (arriving != 0 && v.place != null) {          // the light on the sleeve that is arriving
            lights(pPaper.use(), cover, cLamp, skyType != 0 ? DARK : cWindow, cWash, cSpot).m3("uPlace", v.place).quadTo(paper);
        }
        if (skyType != 0) {                              // the weather is soft: half the size of the screen
            int pw = Math.min(960, W / 2), ph = Math.min(540, H / 2);
            boolean fresh = false;
            if (pane == null || pane.w != pw || pane.h != ph) { if (pane != null) pane.free(); pane = new Target(pw, ph, GL_RGB10_A2); fresh = true; }
            if (pPane == null) pPane = new Prog("quad", "pane");
            if (!even || both || fresh || skyType == 2) pPane.use().tex("uShadowS", shadow.tex[0]).tex("uSky", skyType == 1 ? rainTex : skyTex)
                    .f("uOut", skyType, (float) (time % 7200), 0, skyW).m3("uSkyWall", v.skyWall).m3("uSkyDeck", v.skyDeck).quadTo(pane);
        }
        took(2);

        // the screen shows a little less than the plate: room to drift, against burn-in
        float cx = (1 - ZOOM) / 2 * (1 + (oled ? sin(time / 97) * 0.8f : 0)), cy = (1 - ZOOM) / 2 * (1 + (oled ? cos(time / 131) * 0.8f : 0));
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glViewport(0, 0, W, H);
        glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
        float exposure = film0[0] * (0.30f + brightnessN / 10f * 0.95f), black = oled ? Math.max(film0[3], 0.012f) : film0[3], white1 = 1 / (1 - black), black1 = black / (1 - black);
        float vig = dark ? 0 : top ? 0.38f : 0.55f, shown = fade * dim;
        Prog c = skyType != 0 ? pWeather : pCompose;
        c.use().tex("uStill", still.tex[0]).tex("uCandle", still.tex[1]).tex("uFlick", flick.tex[0]).tex("uMask0", v.plate(6)).tex("uLabel", arriving != 0 ? arriving : cover).tex("uLabelOld", cover)
                .tex("uSheen", sheen).tex("uNoise", noise).cube(lut)
                .f("uCrop", ZOOM, ZOOM, cx, cy).f("uFlip", 1).f("uKc", v.k[CANDLE]).f("uSk", SK).f("uLabelMix", smooth(0.15f, 0.7f, slideT))
                .f("uCandleC", burning ? cCandle[0] * fb : 0, burning ? cCandle[1] * fb : 0, burning ? cCandle[2] * fb : 0).m3("uDisc", v.disc)
                .f("uRec", S[0], S[1], v.recordR, v.labelR).f("uRot", cos(ra), sin(ra)).f("uFilm", exposure, white1, black1).f("uVig", vig, shown)
                .f("uSeed", (int) (Math.random() * 128) / 128f, (int) (Math.random() * 128) / 128f);
        if (skyType != 0) c.tex("uWindow", still.tex[2]).tex("uPane", pane.tex[0])
                .f("uOut", skyType, (float) (time % 7200), v.k[WINDOW], skyW).v3("uWindowC", cWindow);
        glDrawArrays(GL_TRIANGLES, 0, 3);

        if (arriving != 0 && v.place != null) sleeve(cx, cy, exposure, white1, black1, vig, shown, burning, ra);

        // arm: first its reflection in the vinyl, then itself
        glBindVertexArray(armVao);
        glEnable(GL_DEPTH_TEST);
        pArm.use().tex("uEnv", env.tex[0]).tex("uMask0", v.plate(6)).cube(lut).m4("uModel", M).m4("uViewProj", v.vp).f("uCrop", ZOOM, ZOOM, cx, cy)
                .v3("uEye", v.eye).v3("uMetal", metal).f("uEk", EK).f("uFilm", exposure, white1, black1).f("uVig", vig, shown).f("uMirror", 1, S[2]).f("uSeen", 0);
        // the reflection is see-through: depth first, so that each point is drawn once
        glColorMask(false, false, false, false);
        glDrawElements(GL_TRIANGLES, armCount, GL_UNSIGNED_SHORT, 0);
        glColorMask(true, true, true, true);
        glEnable(GL_BLEND);
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
        glDepthFunc(GL_EQUAL);
        glDrawElements(GL_TRIANGLES, armCount, GL_UNSIGNED_SHORT, 0);
        glDepthFunc(GL_LESS);
        glDisable(GL_BLEND);
        glClear(GL_DEPTH_BUFFER_BIT);
        pArm.f("uMirror", 0, S[2]).f("uSeen", 1);
        glDrawElements(GL_TRIANGLES, armCount, GL_UNSIGNED_SHORT, 0);
        glDisable(GL_DEPTH_TEST);
        if (lit[LAMP] > 0.02f && v.lamp[2] < 0.3f) glow(cx, cy, shown);
        if (burning || smoke > 0.01f) flame(burning, cx, cy, shown);
        glBindVertexArray(0);
    }

    private static final String[] UP = {"uP[0]", "uP[1]", "uP[2]", "uP[3]", "uP[4]", "uP[5]", "uP[6]"};

    /** The light of the moment, kept while the still image is drawn in parts. */
    private void keepLights() {
        System.arraycopy(cLamp, 0, sLamp, 0, 3);
        System.arraycopy(skyType != 0 ? DARK : cWindow, 0, sWindow, 0, 3);
        System.arraycopy(cWash, 0, sWash, 0, 3);
        System.arraycopy(cSpot, 0, sSpot, 0, 3);
        sCover = cover;
        Arrays.fill(gaps, 9);
        if (bands != null) for (int i = 1; i < bands.length && i <= 16; i++) gaps[i - 1] = mix(v.out, v.in, bands[i][0]);
    }

    private void stillLight(Target t) { lights((skyType != 0 ? pStillSky : pStill).use(), sCover, sLamp, sWindow, sWash, sSpot).quadTo(t); }

    private Prog lights(Prog p, int art, float[] lampC, float[] windowC, float[] washC, float[] spotC) {
        return p.tex("uLamp", v.plate(2)).tex("uWindow", v.plate(3)).tex("uWash", v.plate(4)).tex("uSpot", v.plate(5)).tex("uCandle", v.plate(0))
                .tex("uMask0", v.plate(6)).tex("uMask1", v.plate(7)).tex("uMask2", v.plate(8)).tex("uShadow", shadow.tex[0])
                .tex("uCover", art).tex("uText", text)
                .tex("uAddA", wax != null ? wax.add[0] : black).tex("uAddB", wax != null ? wax.add[1] : black).tex("uRatioA", wax != null ? wax.ratio[0] : same).tex("uRatioB", wax != null ? wax.ratio[1] : same)
                .f("uBurn", wax != null ? 1 : 0, waxF)
                .f("uK", v.k[1], v.k[2], v.k[3], v.k[4]).f("uKc", v.k[CANDLE]).v3("uLampC", lampC).v3("uWindowC", windowC).v3("uWashC", washC).v3("uSpotC", spotC)
                .v3("uPlinth", plinth).v3("uWallC", wall).v3("uWax", waxC).v3("uDesk", desk).v3("uMetal", metal)
                .m3("uCoverM", v.coverM != null ? v.coverM : IDENTITY).m3("uTextM", v.textM).m3("uDisc", v.disc).f("uSpindle", v.spindle[0], v.spindle[1]).v4("uGaps", gaps)
                .f("uHasCover", hasCover && v.coverM != null ? 1 : 0).f("uTextOn", wallText && v.name.equals("room") ? 1 : 0).f("uSk", SK);
    }

    private void sleeve(float cx, float cy, float exposure, float white1, float black1, float vig, float shown, boolean burning, double ra) throws Exception {
        float[] m = v.place;
        float px = 1 / ((float) Math.hypot(m[0] / m[8], m[1] / m[8]) * W), run = Math.min(0.12f, Math.abs(slideV)) * 0.5f, near = 1 - (float) Math.pow(1 - slideT, 1.4);
        if (skyType != 0 && pSleeveSky == null) pSleeveSky = new Prog("sleeve", "compose", "SKY", "SLEEVE");
        glEnable(GL_BLEND);
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
        Prog p = (skyType != 0 ? pSleeveSky : pSleeve).use().tex("uStill", paper.tex[0]).tex("uCandle", paper.tex[1]).tex("uFlick", flick.tex[0]).tex("uLabel", arriving).tex("uNoise", noise).cube(lut)
                .m3("uPlace", m).f("uAt", slideX, slideY).f("uEdge", px + run * 0.5f, px, mix(0.16f, 0.03f, near), 0.55f).f("uSoft", run, clamp(slideLeft, 0, 1))
                .f("uCrop", ZOOM, ZOOM, cx, cy).f("uKc", v.k[CANDLE]).f("uSk", SK)
                .f("uCandleC", burning ? cCandle[0] * fb : 0, burning ? cCandle[1] * fb : 0, burning ? cCandle[2] * fb : 0)
                .f("uFilm", exposure, white1, black1).f("uVig", vig, shown).f("uSeed", (int) (Math.random() * 128) / 128f, (int) (Math.random() * 128) / 128f);
        if (skyType != 0) p.tex("uWindow", paper.tex[2]).tex("uPane", pane.tex[0])
                .f("uOut", skyType, (float) (time % 7200), v.k[WINDOW], skyW).v3("uWindowC", cWindow);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        glDisable(GL_BLEND);
    }

    /** Only this part of an image, a little more on each side. */
    private void cut(Target t, float x0, float y0, float x1, float y1) {
        clip[0] = Math.max(0, (int) (x0 * t.w) - 4);
        clip[1] = Math.max(0, (int) (y0 * t.h) - 4);
        clip[2] = Math.max(1, Math.min(t.w, (int) (x1 * t.w) + 4) - clip[0]);
        clip[3] = Math.max(1, Math.min(t.h, (int) (y1 * t.h) + 4) - clip[1]);
        glScissor(clip[0], clip[1], clip[2], clip[3]);
    }

    private final int[] clip = new int[4];

    /** Every film has its cube, drawn when it is chosen. */
    private void drawLut() {
        if (lutContrast == film0[1] && lutColour == film0[2]) return;
        lutContrast = film0[1];
        lutColour = film0[2];
        glBindFramebuffer(GL_FRAMEBUFFER, lutFbo);
        glViewport(0, 0, 32, 32);
        pFilm.use().f("uCrop", 1, 1, 0, 0).f("uFlip", -1);
        for (int i = 0; i < 32; i++) {
            glFramebufferTextureLayer(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, lut, 0, i);
            pFilm.f("uLook", i, lutContrast, lutColour);
            glDrawArrays(GL_TRIANGLES, 0, 3);
        }
    }

    private final float[] flickBox = new float[4];

    /** For the candle, every frame: shadow times flicker. For the other lights: only their shadows. */
    private void shadows(boolean candle) {
        float[] b = candle ? flickBox : box;
        shadowBox(candle ? 0 : 1, candle ? 0 : 3, b);
        Prog p = (candle ? pFlick : pShadow).use().tex("uMask0", v.plate(6)).tex("uMask1", v.plate(7)).m3("uDisc", v.disc).m3("uDeck", v.deck).m3("uWall", v.wallM)
                .f("uDiscZ", v.spindle[2]).f("uDeckZ", v.deckZ).f("uWallY", WALL_Y).v3("uCapA", capA).v3("uCapB", capB).v1("uCapR", CAP_R)
                .v4("uLight", lights).f("uBox", b[0], b[1], b[2], b[3]);
        if (candle) p.tex("uMove", wax != null ? wax.move[0] : v.plate(1)).tex("uMoveB", wax != null ? wax.move[1] : v.plate(1)).f("uBurn", wax != null ? waxF : 0).f("uFlameW", w[0], w[1], w[2]);
        else if (wax != null) p.tex("uBase", wax.base).v4("uStood", v.waxBox).v4("uBaseT", v.baseT);
        else p.tex("uBase", black).f("uStood", 0, 0, 0, 0);
        p.quadTo(candle ? flick : shadow);
    }

    /** The part of the plate where the arm can cast its shadow: from the arm to where each light throws it, on the turntable and on the wall. */
    private void shadowBox(int from, int to, float[] b) {
        b[0] = b[1] = 1;
        b[2] = b[3] = 0;
        boolean all = false;
        for (int i = 0; i < 6; i++) {
            float[] c = i < 3 ? capA : capB;
            int n = i % 3 * 3;
            float px = c[n], py = c[n + 1], pz = c[n + 2], r = CAP_R[i % 3];
            all |= !reach(px, py, pz, r, b);
            for (int l = from; l <= to; l++) {
                float x = lights[l * 4], y = lights[l * 4 + 1], z = lights[l * 4 + 2], size = lights[l * 4 + 3];
                if (size == 0) continue;                 // off
                if (z > pz + 0.004f) all |= !thrown(x, y, z, px, py, pz, (z - v.deckZ) / (z - pz), r, size, b);
                else all = true;
                if (py > y + 0.004f) {
                    float k = (WALL_Y - y) / (py - y);
                    if (z + (pz - z) * k > v.deckZ) all |= !thrown(x, y, z, px, py, pz, k, r, size, b);
                }
            }
        }
        if (all) { b[0] = b[1] = -1; b[2] = b[3] = 2; }
    }

    private boolean thrown(float x, float y, float z, float px, float py, float pz, float k, float r, float size, float[] b) {
        return k <= 1 || reach(x + (px - x) * k, y + (py - y) * k, z + (pz - z) * k, r + size * (k - 1) + 0.001f, b);
    }

    private boolean reach(float x, float y, float z, float r, float[] b) {
        float[] m = v.vp;
        float q = m[3] * x + m[7] * y + m[11] * z + m[15];
        if (q < 0.05f) return false;                     // behind the camera
        float ux = 0.5f + 0.5f * (m[0] * x + m[4] * y + m[8] * z + m[12]) / q, uy = 0.5f - 0.5f * (m[1] * x + m[5] * y + m[9] * z + m[13]) / q, e = r * 3 / q;
        b[0] = Math.min(b[0], ux - e);
        b[1] = Math.min(b[1], uy - e * 1.78f);
        b[2] = Math.max(b[2], ux + e);
        b[3] = Math.max(b[3], uy + e * 1.78f);
        return true;
    }

    /** A point of the room on the plate: y down, height 1. */
    private void onPlate(float x, float y, float z, float[] o) {
        float[] m = v.vp;
        float q = m[3] * x + m[7] * y + m[11] * z + m[15];
        o[0] = (0.5f + 0.5f * (m[0] * x + m[4] * y + m[8] * z + m[12]) / q) * ASPECT;
        o[1] = 0.5f - 0.5f * (m[1] * x + m[5] * y + m[9] * z + m[13]) / q;
    }

    /** A point of the room on the screen: y down, height 1. */
    private void screen(float x, float y, float z, float cx, float cy, float asp, float[] o) {
        float[] m = v.vp;
        float q = m[3] * x + m[7] * y + m[11] * z + m[15];
        float ux = 0.5f + 0.5f * (m[0] * x + m[4] * y + m[8] * z + m[12]) / q, uy = 0.5f - 0.5f * (m[1] * x + m[5] * y + m[9] * z + m[13]) / q;
        o[0] = (ux - cx) / ZOOM * asp;
        o[1] = (uy - cy) / ZOOM;
    }

    /** The halo of the lamp. */
    private void glow(float cx, float cy, float shown) {
        float asp = (float) W / H, g = Math.min(1, (float) Math.sqrt(lit[LAMP] / 1.5f)) * shown * (0.45f + brightnessN * 0.055f);
        screen(v.lamp[0], v.lamp[1], v.lamp[2] - 0.0778f, cx, cy, asp, q0);
        screen(v.lamp[0], v.lamp[1], v.lamp[2] + 0.0778f, cx, cy, asp, q1);
        glEnable(GL_BLEND);
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_COLOR);
        glBindVertexArray(emptyVao);
        pGlow.use().f("uBox", q0[0], q0[1], q1[0] - q0[0], q1[1] - q0[1]).f("uSize", 3.4f, asp).f("uGlow", (bw ? 0.8f : 1) * g, (bw ? 0.8f : 0.72f) * g, (bw ? 0.8f : 0.42f) * g);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        glDisable(GL_BLEND);
    }

    private void flame(boolean burning, float cx, float cy, float shown) {
        float asp = (float) W / H, L = lit[CANDLE];
        float[] B = {v.flameBase[0], v.flameBase[1], wax != null ? flameZ : v.flameBase[2]}, m = v.vp;
        float tall = 0.054f * (0.78f + 0.36f * fh) * clamp((float) Math.sqrt(L), 0.5f, 1.12f);
        screen(B[0], B[1], B[2], cx, cy, asp, q0);
        screen(B[0] + fx * 0.010f, B[1] + fy * 0.006f, B[2] + tall, cx, cy, asp, q1);
        screen(B[0] + 0.012f, B[1], B[2], cx, cy, asp, q2);
        float ux = q1[0] - q0[0], uy = q1[1] - q0[1], len = (float) Math.hypot(ux, uy), min = (float) Math.hypot(q2[0] - q0[0], q2[1] - q0[1]) * 1.3f;
        if (len < min) { ux *= 0.5f; uy = -min; len = (float) Math.hypot(ux, uy); }          // seen from above
        float soft = 0;
        if (v.fstop > 0) {
            float dx = B[0] - v.eye[0], dy = B[1] - v.eye[1], dz = B[2] - v.eye[2], d = (float) Math.sqrt(dx * dx + dy * dy + dz * dz), f = v.lens / 1000;
            soft = f * f / (v.fstop * (v.focus - f)) * Math.abs(d - v.focus) / d / 0.036f * asp / ZOOM / 2 / len;
        }
        glEnable(GL_BLEND);
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_COLOR);
        glBindVertexArray(emptyVao);
        float power = burning ? clamp((float) Math.pow(L, 0.35), 0, 1.1f) * fb * shown * (0.55f + brightnessN * 0.045f) : 0;
        float bz = B[2] + 0.02f, near = (m[2] * B[0] + m[6] * B[1] + m[10] * bz + m[14]) / (m[3] * B[0] + m[7] * B[1] + m[11] * bz + m[15]);
        pFlame.use().tex("uMask1", v.plate(7)).f("uCrop", ZOOM, ZOOM, cx, cy).f("uNear", near).f("uGlowing", 1).f("uBox", q0[0], q0[1], ux, uy).f("uSize", 3.4f, asp).f("uF", (float) (time % 1000), power, fx * 0.10f, soft)
                .f("uTintF", bw ? 0.75f : 1, bw ? 0.75f : 1, bw ? 0.75f : 1).f("uSmoke", burning ? 0 : smoke * shown);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        if (burning) {                                   // the flame itself: the arm can pass in front of it
            glEnable(GL_DEPTH_TEST);
            pFlame.f("uGlowing", 0).f("uSize", 0.75f + soft * 3, asp);
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
            glDisable(GL_DEPTH_TEST);
        }
        glDisable(GL_BLEND);
    }
}
