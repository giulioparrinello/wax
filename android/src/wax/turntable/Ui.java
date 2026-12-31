package wax.turntable;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/** What lies over the room: the title in the corner, short messages, and the menu for the remote. One unit is a hundredth of the width. */
final class Ui extends View {
    private static final int PAPER = 0xfff3e7d3, DIM = 0x85f3e7d3;
    private static final float ROW = 3.8f;

    private final Options opt;
    private final Paint regular, semi, narrow, p = new Paint(Paint.ANTI_ALIAS_FLAG), shade = new Paint();
    private String title = "", artist = "", message;
    private long messageUntil, briefUntil;
    private boolean open, corner, asking, english;
    private int row, accent = 0xffffb05c;
    private String leftText, leftShown = "", hourText, hourShown = "";
    private float menu, wheel, song, note, link, left, ask, slip, hour, u;         // what is on its way: 0 hidden, 1 shown
    private Pair pair, shownPair;                            // the screen with the code for the phone
    private int stage;
    private float[] album = {1, .5f, .2f};
    private long last;

    Ui(Context c, Options opt) {
        super(c);
        this.opt = opt;
        regular = font(c, 400, 100);
        semi = font(c, 600, 100);
        narrow = font(c, 600, 75);
        setWillNotDraw(false);
    }

    private static Typeface face;

    private static Paint font(Context c, int weight, int width) {
        if (face == null) face = Typeface.createFromAsset(c.getAssets(), "Archivo.ttf");
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        p.setTypeface(face);
        if (android.os.Build.VERSION.SDK_INT >= 26) p.setFontVariationSettings("'wght' " + weight + ", 'wdth' " + width);
        return p;
    }

    // ---------- state ----------

    boolean open() { return open; }

    void open(boolean o) {
        open = o;
        if (o) wheel = row;
        wake();
    }

    void song(String title, String artist, boolean changed) {
        this.title = title == null ? "" : title;
        this.artist = artist == null ? "" : artist;
        if (changed) briefUntil = SystemClock.uptimeMillis() + 7000;
        wake();
    }

    void colour(float[] c) { album = c; accent = Colour.accent(c); wake(); }

    void say(String text, long ms) {
        message = text;
        messageUntil = SystemClock.uptimeMillis() + ms;
        wake();
    }

    /** Shows the code for the phone; null puts it away. */
    void pair(Pair p) {
        pair = p;
        if (p != null) { shownPair = p; stage = Pair.WAITING; open = false; messageUntil = 0; }
        wake();
    }

    void stage(int s) { stage = s; wake(); }

    /** The first time: which language. */
    void ask(boolean on) {
        if (on == asking) return;
        asking = on;
        if (on) { english = !Options.italian; slip = english ? 1 : 0; ask = 1; }
        wake();
    }

    boolean asking() { return asking; }

    // the timer's own screen
    private boolean clockOpen;
    private int clockRow;
    private long endsAt;                                     // 0: not running
    private float clock;

    boolean clock() { return clockOpen; }

    void clock(boolean on) {
        clockOpen = on;
        if (on) { open = false; messageUntil = 0; clockRow = endsAt > 0 ? 1 : 0; }
        wake();
    }

    void running(long until) {
        endsAt = until;
        clockRow = until > 0 ? Math.max(1, clockRow) : 0;
        wake();
    }

    void row(int d) { clockRow = Math.max(endsAt > 0 ? 1 : 0, Math.min(opt.timer.size() - 1, clockRow + d)); wake(); }

    void turnRow(int d) {
        Options.Row r = opt.timer.get(clockRow);
        int n = r.values.length, i = opt.index(r) + d;
        opt.set(r.id, r.values[clockRow == 0 ? Math.max(0, Math.min(n - 1, i)) : (i + n) % n]);
        wake();
    }

    String until(long ms) { return android.text.format.DateFormat.getTimeFormat(getContext()).format(new java.util.Date(System.currentTimeMillis() + ms)); }

    void turn() { english = !english; wake(); }

    String answer() { return english ? "en" : "it"; }

    /** The time left, in the corner; null hides it. */
    void left(String s) {
        if (s == null ? leftText == null : s.equals(leftText)) return;
        leftText = s;
        if (s != null) leftShown = s;
        wake();
    }

    /** The time of day for the small clock at the top; null hides it. */
    void hour(String s) {
        if (s == null ? hourText == null : s.equals(hourText)) return;
        hourText = s;
        if (s != null) hourShown = s;
        wake();
    }

    void wake() {
        if (getVisibility() != VISIBLE) setVisibility(VISIBLE);
        last = 0;
        postInvalidateOnAnimation();
    }

    Options.Row current() { return opt.rows.get(row); }

    void move(int d) {
        int n = opt.rows.size();
        int to = (row + d + n) % n;
        if (Math.abs(to - row) > 1) wheel = to - d;           // round the end: comes in from the other side
        row = to;
        wake();
    }

    void nextSection() {
        String s = current().section;
        int i = 0;
        for (int k = 0; k < opt.sections.size(); k++) if (opt.sections.get(k)[0].equals(s)) i = (k + 1) % opt.sections.size();
        for (int k = 0; k < opt.rows.size(); k++) if (opt.rows.get(k).section.equals(opt.sections.get(i)[0])) { row = k; wheel = k; break; }
        wake();
    }

    // ---------- drawing ----------

    private static float to(float x, float goal, float dt, float tau) {
        float n = goal + (x - goal) * (float) Math.exp(-dt / tau);
        return Math.abs(n - goal) < 0.004f ? goal : n;
    }

    @Override protected void onDraw(Canvas c) {
        long now = SystemClock.uptimeMillis();
        float dt = last == 0 ? 0.016f : Math.min(0.1f, (now - last) / 1000f);
        last = now;
        u = getWidth() / 100f;
        String where = opt.get("text");
        boolean painted = where.equals("wall") && opt.get("view").equals("room");
        corner = !open && !clockOpen && pair == null && !asking && !painted && !where.equals("off") && !(where.equals("brief") && now > briefUntil) && !title.isEmpty();
        boolean told = message != null && now < messageUntil;
        float m0 = menu, w0 = wheel, s0 = song, n0 = note, l0 = link, r0 = left, a0 = ask, t0 = slip, c0 = clock, h0 = hour;
        clock = to(clock, clockOpen && pair == null ? 1 : 0, dt, 0.12f);
        menu = to(menu, open ? 1 : 0, dt, 0.08f);
        wheel = to(wheel, row, dt, 0.07f);
        song = to(song, corner ? 1 : 0, dt, 0.25f);
        note = to(note, told && !open && !clockOpen && pair == null && !asking ? 1 : 0, dt, 0.25f);
        link = to(link, pair != null ? 1 : 0, dt, 0.12f);
        left = to(left, leftText != null && !open && !clockOpen && pair == null && !told && !asking ? 1 : 0, dt, 0.25f);
        ask = to(ask, asking ? 1 : 0, dt, 0.2f);
        hour = to(hour, hourText != null && !clockOpen && pair == null && !asking && (!open || current().id.equals("clock")) ? 1 : 0, dt, 0.25f);
        slip = to(slip, english ? 1 : 0, dt, 0.07f);
        if (song > 0) drawSong(c);
        if (note > 0) drawNote(c);
        if (left > 0) {
            regular.setTextSize(1.55f * u);
            regular.setShadowLayer(1.6f * u, 0, 0, fade(0xaa000000, left));
            text(c, regular, leftShown, 95 - regular.measureText(leftShown) / u, 52.6f, 1.55f, fade(0xc7f3e7d3, left));
            regular.clearShadowLayer();
        }
        if (hour > 0) {
            double m = System.currentTimeMillis() / 60_000, far = opt.get("oled").equals("on") ? 0.7 : 0;       // never the same pixels for long
            narrow.setTextSize(2.9f * u);
            narrow.setShadowLayer(1.6f * u, 0, 0, fade(0xaa000000, hour));
            text(c, narrow, hourShown, 95 - narrow.measureText(hourShown) / u + (float) (Math.sin(m / 7) * far), 6.6f + (float) (Math.cos(m / 5) * far), 2.9f, fade(0xdbf3e7d3, hour));
            narrow.clearShadowLayer();
        }
        if (menu > 0) drawMenu(c);
        if (clock > 0) drawClock(c, clock);
        if (link > 0) drawPair(c, shownPair, link);
        if (ask > 0) drawAsk(c, ask);
        if (menu != m0 || wheel != w0 || song != s0 || note != n0 || link != l0 || left != r0 || ask != a0 || slip != t0 || clock != c0 || hour != h0) postInvalidateOnAnimation();
        else if (clockOpen) postInvalidateDelayed(endsAt > 0 ? Math.max(20, (endsAt - SystemClock.elapsedRealtime()) % 1000 + 5) : 5000);
        else if (told) postInvalidateDelayed(messageUntil - now + 20);
        else if (corner && where.equals("brief")) postInvalidateDelayed(Math.max(20, briefUntil - now + 20));
        else if (menu == 0 && song == 0 && note == 0 && link == 0 && left == 0 && ask == 0 && clock == 0 && hour == 0) post(() -> { if (hourText == null && hour == 0 && clock == 0 && !clockOpen && menu == 0 && song == 0 && note == 0 && link == 0 && left == 0 && ask == 0 && !asking && !open && pair == null && leftText == null) setVisibility(GONE); });
        // hidden means one layer less for the television to put together
    }

    private static int fade(int argb, float a) { return Color.argb(Math.round(Color.alpha(argb) * a), Color.red(argb), Color.green(argb), Color.blue(argb)); }

    private float text(Canvas c, Paint q, String s, float x, float y, float size, int colour) {
        q.setTextSize(size * u);
        q.setColor(colour);
        c.drawText(s, x * u, y * u, q);
        return q.measureText(s) / u;
    }

    private String fit(Paint q, String s, float size, float max) {
        q.setTextSize(size * u);
        if (q.measureText(s) <= max * u) return s;
        int n = q.breakText(s, true, max * u - q.measureText("…"), null);
        return s.substring(0, n).trim() + "…";
    }

    private void drawSong(Canvas c) {
        narrow.setShadowLayer(1.6f * u, 0, 0, fade(0xaa000000, song));
        regular.setShadowLayer(1.6f * u, 0, 0, fade(0xaa000000, song));
        text(c, narrow, fit(narrow, title, 2.9f, 46), 5, 50.4f, 2.9f, fade(PAPER, song));
        text(c, regular, fit(regular, artist, 1.55f, 46), 5, 52.6f, 1.55f, fade(0xc7f3e7d3, song));
        narrow.clearShadowLayer();
        regular.clearShadowLayer();
    }

    private void drawNote(Canvas c) {
        String[] lines = message.split("\n");
        float w = 0;
        regular.setTextSize(1.5f * u);
        for (String l : lines) w = Math.max(w, regular.measureText(l) / u);
        float h = lines.length * 2.15f, x = 95 - w, y = 53.4f - h;
        p.setStyle(Paint.Style.FILL);
        p.setColor(fade(0xb3000000, note));
        c.drawRoundRect((x - 1.6f) * u, (y - 1.2f) * u, 96.6f * u, (y + h + 0.9f) * u, u, u, p);
        for (int i = 0; i < lines.length; i++) text(c, regular, lines[i], x, y + 1.25f + i * 2.15f, 1.5f, fade(PAPER, note));
    }

    private void drawMenu(Canvas c) {
        float H = getHeight() / u, a = menu, down = (1 - a) * 1.4f, mid = 43.6f + down, left = 5, value = 30;
        shade.setShader(new LinearGradient(0, (H - 24) * u, 0, H * u, new int[]{0, fade(0x99000000, a), fade(0xe0000000, a), fade(0xff000000, a)}, new float[]{0, .38f, .62f, 1}, Shader.TileMode.CLAMP));
        c.drawRect(0, (H - 24) * u, getWidth(), H * u, shade);

        // the list: the chosen line stays still, the others roll past it
        for (int i = 0; i < opt.rows.size(); i++) {
            float d = i - wheel;
            if (Math.abs(d) > 1.6f) continue;
            float k = Math.max(0, 1 - Math.abs(d) / 1.6f), on = Math.max(0, 1 - Math.abs(d) * 2);
            text(c, on > 0.5f ? semi : regular, opt.rows.get(i).label, left, mid + 0.55f + d * ROW, 1.6f, fade(on > 0.5f ? PAPER : DIM, a * Math.min(1, k * 1.5f)));
        }

        Options.Row r = current();
        p.setStyle(Paint.Style.FILL);
        if (r.range) {
            int n = opt.num(r.id);
            float w = 44, t = (n - r.min) / (float) (r.max - r.min);
            p.setColor(fade(0x33f3e7d3, a));
            c.drawRoundRect(value * u, (mid - 0.17f) * u, (value + w) * u, (mid + 0.17f) * u, u, u, p);
            p.setColor(fade(accent, a * 0.22f));
            if (t > 0) c.drawRoundRect((value - 0.5f) * u, (mid - 0.7f) * u, (value + w * t + 0.5f) * u, (mid + 0.7f) * u, u, u, p);
            p.setColor(fade(accent, a));
            if (t > 0) c.drawRoundRect(value * u, (mid - 0.17f) * u, (value + w * t) * u, (mid + 0.17f) * u, u, u, p);
            text(c, narrow, n == 0 ? r.zero : String.valueOf(n), value + w + 2.2f, mid + 1, 2.9f, fade(PAPER, a));
        } else {
            int at = opt.index(r), from = Math.max(0, Math.min(at - 2, r.values.length - 5));
            float x = value;
            for (int i = from; i < Math.min(from + 5, r.values.length); i++) {
                boolean on = i == at;
                if (r.colors) {
                    float rad = on ? 1.35f : 0.85f, cx = x + rad + (on ? 0.4f : 0);
                    p.setColor(fade(swatch(r.id, r.values[i]), a));
                    c.drawCircle(cx * u, mid * u, rad * u, p);
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth((on ? 0.16f : 0.07f) * u);
                    p.setColor(fade(on ? PAPER : 0x44ffffff, a));
                    c.drawCircle(cx * u, mid * u, (on ? rad + 0.25f : rad) * u, p);
                    p.setStyle(Paint.Style.FILL);
                    x = cx + rad + (on ? 1.1f : 0);
                }
                if (on) x += text(c, narrow, r.names[i], x, mid + 1, 2.9f, fade(PAPER, a));
                else if (!r.colors) x += text(c, regular, r.names[i], x, mid + 0.65f, 1.9f, fade(DIM, a));
                x += 2.2f;
            }
        }

        float x = left;
        for (String[] s : opt.sections) {
            boolean on = s[0].equals(r.section);
            float w = text(c, regular, s[1], x, 53.3f + down, 1.35f, fade(on ? PAPER : DIM, a));
            if (on) { p.setColor(fade(accent, a)); c.drawRect(x * u, (51.4f + down) * u, (x + w) * u, (51.56f + down) * u, p); }
            x += w + 2.4f;
        }
        String hint = r.id.equals("account") ? MainActivity.t("Indietro: chiudi", "Back: close") : MainActivity.t("Centro: prossima sezione    Indietro: chiudi", "Centre: next section    Back: close");
        regular.setTextSize(1.35f * u);
        text(c, regular, hint, 95 - regular.measureText(hint) / u, 53.3f + down, 1.35f, fade(DIM, a));
    }

    /** A big number beside the candle, which stays in sight: on the left, or on the right when the candle is there. */
    private void drawClock(Canvas c, float a) {
        boolean right = opt.get("view").equals("top"), on = endsAt > 0;
        float W = 100 * u, H = getHeight(), x = right ? 61 : 5, y = on ? 12.6f : 10;
        shade.setShader(new LinearGradient(right ? W : 0, 0, right ? 0 : W, 0, new int[]{fade(0xeb000000, a), fade(0xcc000000, a), 0}, new float[]{0, right ? .40f : .34f, right ? .74f : .68f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, W, H, shade);
        x += (right ? 1 : -1) * (1 - a) * 1.5f;
        long left = on ? Math.max(0, endsAt - SystemClock.elapsedRealtime()) : opt.num("timer") * 60_000L;
        boolean sec = left <= 60_000;
        long n = (left + (sec ? 999 : 59_999)) / (sec ? 1000 : 60_000);
        text(c, regular, on ? MainActivity.t("Mancano", "Time left") : opt.timer.get(0).label, x, y, 1.9f, fade(0xc7f3e7d3, a));
        y += 12.6f;
        float w = text(c, narrow, String.valueOf(n), x - 0.5f, y, 15, fade(PAPER, a));
        text(c, narrow, !sec ? MainActivity.t("minuti", "minutes") : n == 1 ? MainActivity.t("secondo", "second") : MainActivity.t("secondi", "seconds"), x + w + 0.8f, y, 3.2f, fade(PAPER, a));
        y += 3.6f;
        text(c, regular, MainActivity.t("Si spegne alle ", "It goes out at ") + until(left), x, y, 1.5f, fade(0xc7f3e7d3, a));
        p.setStyle(Paint.Style.FILL);
        if (!on) {
            y += 4.2f;
            float k = x;
            Options.Row r = opt.timer.get(0);
            for (int i = 0; i < r.values.length; i++) {
                boolean it = i == opt.index(r);
                float q = text(c, regular, r.values[i], k, y, 1.9f, fade(it ? PAPER : DIM, a));
                if (it && clockRow == 0) { p.setColor(fade(accent, a)); c.drawRect(k * u, (y + 0.75f) * u, (k + q) * u, (y + 0.91f) * u, p); }
                k += q + 2.2f;
            }
        }
        y += 4.4f;
        for (int i = 1; i < opt.timer.size(); i++) {
            Options.Row r = opt.timer.get(i);
            boolean it = clockRow == i;
            text(c, regular, r.label, x, y, 1.6f, fade(it ? PAPER : DIM, a));
            float q = text(c, it ? semi : regular, r.names[opt.index(r)], x + 13, y, 1.6f, fade(it ? PAPER : DIM, a));
            if (it) { p.setColor(fade(accent, a)); c.drawRect((x + 13) * u, (y + 0.65f) * u, (x + 13 + q) * u, (y + 0.81f) * u, p); }
            y += 3.1f;
        }
        String go = on ? MainActivity.t("Centro: spegni il timer", "Centre: stop the timer") : MainActivity.t("Centro: accendi la candela", "Centre: light the candle");
        semi.setTextSize(1.6f * u);
        float g = semi.measureText(go) / u;
        y += 0.6f;
        p.setColor(fade(PAPER, a));
        c.drawRoundRect(x * u, y * u, (x + g + 4.4f) * u, (y + 3.9f) * u, 2 * u, 2 * u, p);
        text(c, semi, go, x + 2.2f, y + 2.5f, 1.6f, fade(0xff17100b, a));
    }

    /** The two languages, each in its own words; the line slips under the one chosen. */
    private void drawAsk(Canvas c, float a) {
        c.drawColor(fade(0x99000000, a));
        float size = 6.4f, gap = 7, y = 30 + (1 - a);
        narrow.setTextSize(size * u);
        float w0 = narrow.measureText("Italiano") / u, w1 = narrow.measureText("English") / u, x0 = 50 - (w0 + gap + w1) / 2, x1 = x0 + w0 + gap;
        text(c, narrow, "Italiano", x0, y, size, fade(english ? DIM : PAPER, a));
        text(c, narrow, "English", x1, y, size, fade(english ? PAPER : DIM, a));
        float x = x0 + (x1 - x0) * slip, w = w0 + (w1 - w0) * slip;
        p.setStyle(Paint.Style.FILL);
        p.setColor(fade(accent, a));
        c.drawRect(x * u, (y + 1.5f) * u, (x + w) * u, (y + 1.72f) * u, p);
        String s = english ? "Left or right to choose, centre to confirm" : "Destra o sinistra per scegliere, centro per confermare";
        regular.setTextSize(1.5f * u);
        text(c, regular, s, 50 - regular.measureText(s) / u / 2, y + 6.4f, 1.5f, fade(0xc7f3e7d3, a));
    }

    /** The code on a card the colour of paper, and what to do next to it. */
    private void drawPair(Canvas c, Pair q, float a) {
        if (q == null) return;
        c.drawColor(fade(0xeb000000, a));
        float side = 29, x = 12, y = (56.25f - side) / 2 + (1 - a), m = side / (Qr.N + 8);
        p.setStyle(Paint.Style.FILL);
        p.setColor(fade(PAPER, a));
        c.drawRoundRect(x * u, y * u, (x + side) * u, (y + side) * u, u, u, p);
        p.setColor(fade(0xff000000, a));
        p.setAntiAlias(false);
        for (int r = 0; r < Qr.N; r++) for (int k = 0; k < Qr.N; k++) {
            if (!q.qr[r][k]) continue;
            int n = 1;
            while (k + n < Qr.N && q.qr[r][k + n]) n++;                 // one piece for each run: no hairlines between modules
            c.drawRect(Math.round((x + (k + 4) * m) * u), Math.round((y + (r + 4) * m) * u), Math.round((x + (k + n + 4) * m) * u), Math.round((y + (r + 5) * m) * u), p);
            k += n;
        }
        p.setAntiAlias(true);
        float left = x + side + 6;
        text(c, narrow, MainActivity.t("Collega Spotify", "Connect Spotify"), left, y + 4.2f, 5, fade(PAPER, a));
        text(c, regular, MainActivity.t("Inquadra il codice con il telefono.", "Point your phone's camera at the code."), left, y + 9, 1.9f, fade(PAPER, a));
        text(c, regular, MainActivity.t("Deve essere sulla stessa rete Wi-Fi della TV.", "It must be on the same Wi-Fi as the TV."), left, y + 11.8f, 1.9f, fade(0xb8f3e7d3, a));
        text(c, regular, MainActivity.t("Oppure apri questo indirizzo nel browser:", "Or open this address in a browser:"), left, y + 16.6f, 1.5f, fade(0xb8f3e7d3, a));
        text(c, semi, q.address, left, y + 19.3f, 1.9f, fade(PAPER, a));
        String now = stage == Pair.WAITING ? MainActivity.t("In attesa del telefono", "Waiting for the phone") : stage == Pair.OPENED ? MainActivity.t("Telefono collegato: incolla lì il Client ID", "Phone connected: paste the Client ID there")
                : stage == Pair.LOGIN ? MainActivity.t("Accedi a Spotify dal telefono", "Log in to Spotify on the phone") : MainActivity.t("Controllo con Spotify", "Checking with Spotify");
        p.setColor(fade(stage == Pair.WAITING ? DIM : accent, a));
        c.drawCircle((left + 0.55f) * u, (y + side - 1.75f) * u, 0.5f * u, p);
        text(c, regular, now, left + 2, y + side - 1.2f, 1.5f, fade(PAPER, a));
        String back = MainActivity.t("Indietro: annulla", "Back: cancel");
        regular.setTextSize(1.35f * u);
        text(c, regular, back, 95 - regular.measureText(back) / u, 53.3f, 1.35f, fade(DIM, a));
    }

    private int swatch(String id, String v) {
        float[] c = v.equals("album") ? album : opt.tint(id, v), k = id.equals("metal") ? new float[]{.83f, .58f, .27f} : id.equals("washColor") ? new float[]{1, 1, 1} : new float[]{.62f, .62f, .62f};
        float m = 1;
        for (int i = 0; i < 3; i++) m = Math.max(m, c[i] * k[i]);
        return Color.rgb(Colour.srgb(c[0] * k[0] / m), Colour.srgb(c[1] * k[1] / m), Colour.srgb(c[2] * k[2] / m));
    }

    // ---------- the title as paint on the wall ----------

    /** With the time, that is what is large, and the song small underneath. */
    static Bitmap wall(Context c, String time, String title, String artist) {
        if (time == null) return wall(c, title, artist);
        Bitmap b = Bitmap.createBitmap(1024, 384, Bitmap.Config.ARGB_8888);
        Canvas g = new Canvas(b);
        g.drawColor(Color.BLACK);
        boolean song = title != null && !title.isEmpty();
        line(g, font(c, 600, 62), time, song ? 240 : 268, song ? 214 : 288, 255);
        if (song) { line(g, font(c, 600, 62), title, 60, 300, 255); line(g, font(c, 400, 100), artist, 40, 354, 209); }
        return b;
    }

    private static void line(Canvas g, Paint q, String s, float size, float y, int alpha) {
        q.setTextAlign(Paint.Align.CENTER);
        q.setColor(Color.WHITE);
        q.setAlpha(alpha);
        q.setTextSize(size);
        float w = q.measureText(s);
        if (w > 980) q.setTextScaleX(980 / w);
        g.drawText(s, 512, y, q);
    }

    private static Bitmap wall(Context c, String title, String artist) {
        Bitmap b = Bitmap.createBitmap(1024, 384, Bitmap.Config.ARGB_8888);
        Canvas g = new Canvas(b);
        g.drawColor(Color.BLACK);
        if (title == null || title.isEmpty()) return b;
        Paint q = font(c, 600, 62), r = font(c, 400, 100);
        q.setTextAlign(Paint.Align.CENTER);
        r.setTextAlign(Paint.Align.CENTER);
        q.setColor(Color.WHITE);
        r.setColor(Color.WHITE);
        r.setAlpha(209);
        float size = 150;
        List<String> lines = new ArrayList<>();
        for (; size > 60; size -= 6) {
            q.setTextSize(size);
            lines.clear();
            lines.add("");
            for (String w : title.split(" ")) {
                String l = lines.get(lines.size() - 1), n = (l + " " + w).trim();
                if (l.isEmpty() || q.measureText(n) <= 990) lines.set(lines.size() - 1, n); else lines.add(w);
            }
            boolean fits = lines.size() <= (size > 104 ? 1 : 2);
            for (String l : lines) fits &= q.measureText(l) <= 990;
            if (fits) break;
        }
        while (lines.size() > 2) lines.remove(lines.size() - 1);
        float h = lines.size() * size * .92f + 74, y = (384 - h) / 2 + size * .80f;
        for (String l : lines) {
            q.setTextScaleX(1);
            float w = q.measureText(l);
            if (w > 990) q.setTextScaleX(990 / w);
            g.drawText(l, 512, y, q);
            y += size * .92f;
        }
        r.setTextSize(46);
        float w = r.measureText(artist);
        if (w > 980) r.setTextScaleX(980 / w);
        g.drawText(artist, 512, y - size * .80f + 66, r);
        return b;
    }
}
