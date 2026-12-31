package wax.turntable;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Shader;

/** Invented records, to see the room without an account. */
final class Demo {
    private Demo() { }

    static final long LENGTH = 180_000;
    static final String[][] SONGS = {{"Tre stanze in agosto", "Lena Vasari Quartet"}, {"Sale di mezzanotte", "Orsa Minore"}, {"Carta velina", "I Notturni"}, {"Onda lunga", "Marea Statica"}};
    static final float[][] BANDS = {{0, .21f}, {.21f, .39f}, {.39f, .62f}, {.62f, .80f}, {.80f, 1}};

    static Bitmap cover(int i) {
        Bitmap b = Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        if (i == 1) {
            p.setShader(new LinearGradient(0, 0, 0, 640, new int[]{0xff0d1b3e, 0xffd8452e, 0xfff6b13d}, new float[]{0, .55f, 1}, Shader.TileMode.CLAMP));
            c.drawPaint(p);
            p.setShader(null);
            p.setColor(0xfffbe7c0);
            c.drawCircle(320, 350, 120, p);
            p.setColor(0xff0d1b3e);
            for (int k = 0; k < 9; k++) c.drawRect(0, 372 + k * 30, 640, 376 + k * 32.4f, p);
        } else if (i == 0) {
            c.drawColor(0xff0e5e5a);
            int[] cs = {0xfff0c84b, 0xffe8683a, 0xffefe6d2, 0xff112233};
            for (int k = 0; k < 26; k++) {
                p.setColor(cs[k % 4]);
                c.save();
                c.translate(320, 320);
                c.rotate((float) Math.toDegrees(k * 2.4));
                c.drawRect(20 + k * 9, -26, 80 + k * 9, 26 - k, p);
                c.restore();
            }
        } else if (i == 2) {
            c.drawColor(0xffece3d6);
            p.setColor(0xff7a1f6d);
            c.drawCircle(240, 260, 190, p);
            p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.MULTIPLY));
            p.setColor(0xffe23d6b);
            c.drawCircle(390, 380, 190, p);
        } else {
            c.drawColor(0xff10131a);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(5);
            p.setColor(0xff4f7bff);
            for (int k = 0; k < 24; k++) {
                Path w = new Path();
                for (int x = 0; x <= 640; x += 8) {
                    double d = Math.exp(-Math.pow((x - 320) / 130.0, 2));
                    float y = (float) (120 + k * 18 - d * (60 + 50 * Math.sin(k * 1.7 + x * .02)));
                    if (x == 0) w.moveTo(x, y); else w.lineTo(x, y);
                }
                c.drawPath(w, p);
            }
        }
        return b;
    }
}
