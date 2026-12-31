package wax.turntable;

import android.graphics.Bitmap;
import android.graphics.Color;

/** The colour of the cover for the wall light: the hue that is both common and vivid. Linear light. */
final class Colour {
    private Colour() { }

    static float[] of(Bitmap img) {
        Bitmap s = Bitmap.createScaledBitmap(img, 24, 24, true);
        int[] px = new int[576];
        s.getPixels(px, 0, 24, 0, 0, 24, 24);
        float[][] bins = new float[12][4];
        for (int p : px) {
            float r = Color.red(p) / 255f, g = Color.green(p) / 255f, b = Color.blue(p) / 255f, mx = Math.max(r, Math.max(g, b)), mn = Math.min(r, Math.min(g, b)), sat = mx > 0 ? (mx - mn) / mx : 0;
            if (mx < 0.12f || sat < 0.18f) continue;
            float h = mx == r ? ((g - b) / (mx - mn) + 6) % 6 : mx == g ? (b - r) / (mx - mn) + 2 : (r - g) / (mx - mn) + 4, w = sat * (0.4f + mx);
            float[] k = bins[(int) (h * 2) % 12];
            k[0] += w;
            k[1] += (float) Math.pow(r, 2.2) * w;
            k[2] += (float) Math.pow(g, 2.2) * w;
            k[3] += (float) Math.pow(b, 2.2) * w;
        }
        float[] best = bins[0];
        for (float[] b : bins) if (b[0] > best[0]) best = b;
        if (best[0] < 2) return new float[]{0.80f, 0.74f, 0.66f};
        float m = Math.max(best[1], Math.max(best[2], best[3]));
        float[] c = new float[3];
        for (int i = 0; i < 3; i++) c[i] = (float) Math.pow(best[i + 1] / m, 1.35);
        float k = Math.min(2.2f, Math.max(0.75f, 0.36f / (0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2])));
        for (int i = 0; i < 3; i++) c[i] *= k;
        return c;
    }

    /** The same colour, bright enough for the menu. */
    static int accent(float[] c) {
        float m = Math.max(c[0], Math.max(c[1], c[2]));
        return Color.rgb(srgb(Math.max(c[0] / m, 0.22f)), srgb(Math.max(c[1] / m, 0.22f)), srgb(Math.max(c[2] / m, 0.22f)));
    }

    static int srgb(float x) { return Math.min(255, Math.round(255 * (float) Math.pow(Math.max(0, x), 1 / 2.2))); }
}
