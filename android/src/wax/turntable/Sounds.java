package wax.turntable;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.content.res.AssetManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.SystemClock;
import android.util.Log;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/**
 * The sounds of the weather and the background noises, on their own volume: same mix as web/sounds.js.
 * It never asks for the audio focus, so Spotify keeps playing underneath when it runs on the same stick.
 */
final class Sounds {
    private static final int RATE = 48000, CHUNK = 1920, JOIN = 4800, SETTLE = 700;          // 40 ms, and a tenth of a second where a loop closes

    /** A recording that plays: gain follows target, a chunk at a time. */
    private static final class Voice {
        String name;
        short[] pcm;
        int at;
        boolean loop;
        float gain, target;
        long from;
    }

    private final AssetManager assets;
    private final Object lock = new Object();
    // what is wanted, under the lock
    private String weather = "clear", noise = "none";
    private float volume;
    private boolean on = true, started;
    private Thread mixer;
    private final List<Voice> voices = new ArrayList<>();
    private Thread loader;                                                      // one sound at a time, and only when the choice has settled
    private long changedAt = -SETTLE;
    private final Set<String> broken = new HashSet<>();
    private Voice near, far;                                                    // the next thunders, already decoded
    private int lastNear, lastFar;

    Sounds(Context c) { assets = c.getAssets(); }

    void set(Options o) {
        synchronized (lock) {
            if (!o.get("weather").equals(weather) && started) changedAt = SystemClock.elapsedRealtime();
            weather = o.get("weather");
            noise = o.get("noise");
            on = "on".equals(o.get("sounds"));
            float v = o.num("weatherVol") / 10f;
            volume = 1.6f * v * v;
            next();
        }
    }

    void start() { synchronized (lock) { started = true; next(); } }

    void stop() { synchronized (lock) { started = false; next(); } }

    boolean audible() { synchronized (lock) { return audibleNow(); } }

    private boolean audibleNow() { return started && on && volume > 0 && !(weather.equals("clear") && noise.equals("none")); }

    /** When the candle goes out: two strokes of a bell, on their own volume. Same as web/sounds.js. */
    void bell() {
        new Thread(() -> {
            float[][] parts = {{0.5f, 0.30f, 3.2f}, {1, 0.50f, 2.6f}, {1.19f, 0.22f, 2.0f}, {1.5f, 0.12f, 1.6f}, {2, 0.20f, 1.3f}, {2.51f, 0.10f, 0.9f}, {3.01f, 0.06f, 0.6f}, {4.1f, 0.04f, 0.35f}};
            int n = RATE * 9;
            float[] x = new float[n];
            for (float[] p : parts) for (int k = 0; k < 2; k++) {
                int from = k * RATE * 24 / 10;
                double w = 2 * Math.PI * 392 * p[0] / RATE;
                float g = 0.24f * p[1] * (k == 0 ? 1 : 0.7f), fall = (float) Math.exp(-1.0 / (p[2] * RATE));
                for (int i = 0; from + i < n; i++, g *= fall) x[from + i] += g * Math.min(1, i / 192f) * (float) Math.sin(w * i);
            }
            short[] s = new short[n];
            for (int i = 0; i < n; i++) s[i] = (short) (32767 * clip(x[i] * Math.min(1, (n - i) / 24000f), 1));
            AudioTrack t = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(n * 2).build();
            try {
                t.write(s, 0, n);
                t.play();
                Thread.sleep(9_300);
            } catch (InterruptedException | IllegalStateException e) {
                Log.w("Wax", "bell", e);
            } finally {
                t.release();
            }
        }, "wax-bell").start();
    }

    /** Brings the voices in line with what is wanted. Under the lock. */
    private void next() {
        String loop = weather.equals("clear") || !audibleNow() ? null : weather;
        for (Voice v : voices) {
            if (!v.loop) { if (!"storm".equals(loop)) v.target = 0; continue; }
            v.target = v.name.equals(loop) ? 1 : 0;
        }
        if (!"storm".equals(loop)) near = far = null;
        if (loader == null && missing() != null) {
            loader = new Thread(this::load, "wax-sound");
            loader.start();
        }
        if (audibleNow() && mixer == null) {
            mixer = new Thread(this::mix, "wax-mixer");
            mixer.start();
        }
        lock.notifyAll();
    }

    /** What has to be decoded next: the weather, then one near thunder and one far, that wait ready. Under the lock. */
    private String missing() {
        if (weather.equals("clear") || !audibleNow()) return null;
        boolean there = broken.contains(weather);
        for (Voice v : voices) there |= v.loop && v.name.equals(weather);
        return !there ? weather : !weather.equals("storm") ? null : near == null ? "near" : far == null ? "far" : null;
    }

    private void load() {
        while (true) {
            String what, name;
            synchronized (lock) {
                long left;
                while ((left = changedAt + SETTLE - SystemClock.elapsedRealtime()) > 0) {
                    try { lock.wait(left); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                }
                what = missing();
                if (what == null) { loader = null; return; }
                name = what;
                if (what.equals("near") || what.equals("far")) {
                    boolean n = what.equals("near");
                    int k;
                    do k = (n ? 1 : 4) + (int) (Math.random() * 3); while (k == (n ? lastNear : lastFar));
                    if (n) lastNear = k; else lastFar = k;
                    name = "thunder-" + k;
                }
            }
            short[] a = decode(name, what);
            synchronized (lock) {
                if (!what.equals(missing())) continue;                          // no longer wanted
                if (a == null && name.equals(what)) { broken.add(name); continue; }
                Voice v = new Voice();
                v.name = name;
                v.pcm = a == null ? new short[2] : a;
                if (what.equals("near")) near = v; else if (what.equals("far")) far = v;
                else {
                    v.pcm = closed(a);
                    v.loop = true;
                    v.target = 1;
                    voices.add(v);
                }
                lock.notifyAll();
            }
        }
    }

    /** The end melts into the beginning, whatever the decoder cut away. */
    private static short[] closed(short[] a) {
        int n = Math.min(JOIN * 2, a.length / 4), len = a.length - n;
        short[] b = new short[len];
        System.arraycopy(a, 0, b, 0, len);
        for (int i = 0; i < n; i++) {
            float t = (float) (i / 2) / (n / 2);
            b[i] = (short) clip(a[i] * (float) Math.sqrt(t) + a[len + i] * (float) Math.sqrt(1 - t), 32767);
        }
        return b;
    }

    /** The nearer the lightning, the sooner and the sharper. */
    void thunder(float delay, float power) {
        synchronized (lock) {
            if (!audibleNow()) return;
            boolean n = power > 0.62f;
            Voice v = n ? near : far;
            if (v == null) return;
            if (n) near = null; else far = null;
            v.gain = v.target = 0.45f + 0.65f * power;
            v.from = SystemClock.elapsedRealtime() + (long) (delay * 1000);
            voices.add(v);
            next();
        }
    }

    // ---------- the mixer ----------

    private int seed = 0x2545F491;

    private float white() {
        seed ^= seed << 13;
        seed ^= seed >>> 17;
        seed ^= seed << 5;
        return seed / 2147483648f;
    }

    private static float clip(float x, float m) { return Math.max(-m, Math.min(m, x)); }

    private void mix() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO);
        AudioTrack t = null;
        try {
            int min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            t = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                    .setBufferSizeInBytes(Math.max(min, CHUNK * 4 * 5)).build();
            t.play();
            float[] m = new float[CHUNK * 2], p = new float[8];
            short[] out = new short[CHUNK * 2];
            float master = 0, ng = 0;
            String kind = "none";
            while (true) {
                float vol, nt;
                List<Voice> now;
                synchronized (lock) {
                    boolean a = audibleNow();
                    vol = a ? volume : 0;
                    // silence for good: let go of the audio output
                    if (!a && master < 0.0005f) {
                        voices.clear();
                        mixer = null;
                        return;
                    }
                    if (!noise.equals(kind) && ng < 0.001f) { kind = noise; java.util.Arrays.fill(p, 0); }
                    nt = noise.equals(kind) && !kind.equals("none") ? 1 : 0;
                    for (Iterator<Voice> i = voices.iterator(); i.hasNext(); ) { Voice v = i.next(); if (v.target == 0 && v.gain < 0.001f || !v.loop && v.at >= v.pcm.length) i.remove(); }
                    now = new ArrayList<>(voices);
                }
                java.util.Arrays.fill(m, 0);
                long clock = SystemClock.elapsedRealtime();
                for (Voice v : now) {
                    if (clock < v.from) { if (v.target == 0) v.gain = 0; continue; }
                    float g0 = v.gain, g1 = g0 + (v.target - g0) * 0.056f, d = (g1 - g0) / m.length;
                    v.gain = g1;
                    int at = v.at, len = v.pcm.length;
                    for (int i = 0; i < m.length; i++) {
                        if (at >= len) { if (!v.loop) break; at = 0; }
                        m[i] += v.pcm[at++] * (1 / 32768f) * (g0 + d * i);
                    }
                    v.at = at;
                }
                float n1 = ng + (nt - ng) * 0.1f, nd = (n1 - ng) / m.length;
                if (n1 > 0.0005f && !kind.equals("none")) hiss(kind, m, p, ng, nd);
                ng = n1;
                float e = master + (vol - master) * 0.15f, d = (e - master) / m.length;
                for (int i = 0; i < m.length; i++) {
                    float x = m[i] * (master + d * i), a = Math.abs(x);
                    if (a > 0.7f) x = Math.signum(x) * (0.7f + 0.3f * (float) Math.tanh((a - 0.7f) / 0.3f));
                    out[i] = (short) (x * 32767);
                }
                master = e;
                if (t.write(out, 0, out.length) < 0) throw new IllegalStateException("audio output lost");
            }
        } catch (Exception e) {
            Log.e("Wax", "sounds", e);
            synchronized (lock) { voices.clear(); mixer = null; }
        } finally {
            if (t != null) t.release();
        }
    }

    /** White, pink (Kellet's filter) or brown, at the same loudness as in the preview. */
    private void hiss(String kind, float[] m, float[] p, float g, float d) {
        for (int i = 0; i < m.length; i++) {
            float w = white(), x;
            int c = (i & 1) * 4;
            switch (kind) {
                case "white": x = w * 0.0554f; break;
                case "pink":
                    p[c] = 0.99765f * p[c] + w * 0.0990460f;
                    p[c + 1] = 0.96300f * p[c + 1] + w * 0.2965164f;
                    p[c + 2] = 0.57000f * p[c + 2] + w * 1.0526913f;
                    x = (p[c] + p[c + 1] + p[c + 2] + w * 0.1848f) * PINK;
                    break;
                default:
                    p[c] = 0.996f * p[c] + 0.05f * w;
                    x = p[c] * BROWN;
            }
            m[i] += x * (g + d * i);
        }
    }

    // from the variance of each filter fed with white noise between -1 and 1
    private static final float PINK = 0.0263f, BROWN = 0.1957f;

    // ---------- decoding ----------

    /** An .ogg of the package as 48 kHz stereo samples, or null. */
    /** The whole recording; null if it cannot be read, or if meanwhile something else is wanted. */
    private short[] decode(String name, String what) {
        long t0 = SystemClock.elapsedRealtime();
        MediaExtractor x = new MediaExtractor();
        MediaCodec c = null;
        try (AssetFileDescriptor f = assets.openFd(name + ".ogg")) {
            x.setDataSource(f.getFileDescriptor(), f.getStartOffset(), f.getLength());
            MediaFormat mf = x.getTrackFormat(0);
            x.selectTrack(0);
            c = MediaCodec.createDecoderByType(mf.getString(MediaFormat.KEY_MIME));
            c.configure(mf, null, null, 0);
            c.start();
            short[] a = new short[(int) (mf.getLong(MediaFormat.KEY_DURATION) * RATE / 1_000_000 + RATE) * 2];
            int n = 0;
            boolean fed = false;
            MediaCodec.BufferInfo b = new MediaCodec.BufferInfo();
            while (true) {
                synchronized (lock) { if (!what.equals(missing())) return null; }
                if (!fed) {
                    int i = c.dequeueInputBuffer(0);                               // never wait here while there is sound to take out
                    if (i >= 0) {
                        int s = x.readSampleData(c.getInputBuffer(i), 0);
                        fed = s < 0;
                        c.queueInputBuffer(i, 0, Math.max(0, s), fed ? 0 : x.getSampleTime(), fed ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                        if (!fed) x.advance();
                    }
                }
                int o = c.dequeueOutputBuffer(b, 5000);
                if (o < 0) continue;
                ByteBuffer d = c.getOutputBuffer(o);
                d.position(b.offset);
                d.limit(b.offset + b.size);
                ShortBuffer s = d.order(ByteOrder.nativeOrder()).asShortBuffer();
                int k = Math.min(s.remaining(), a.length - n);
                s.get(a, n, k);
                n += k;
                c.releaseOutputBuffer(o, false);
                long early = n / 2 * 1000L / RATE / 8 - (SystemClock.elapsedRealtime() - t0);        // at full speed the picture stutters: eight times as fast as it plays is enough
                if (early > 3) SystemClock.sleep(early);
                if ((b.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
            }
            Log.i("Wax", "sound " + name + ": " + n / 2 / (float) RATE + " s in " + (SystemClock.elapsedRealtime() - t0) + " ms");
            return java.util.Arrays.copyOf(a, n & ~1);
        } catch (Exception e) {
            Log.e("Wax", "sound " + name, e);
            return null;
        } finally {
            if (c != null) c.release();
            x.release();
        }
    }
}
