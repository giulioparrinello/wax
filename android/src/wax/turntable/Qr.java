package wax.turntable;

import java.nio.charset.StandardCharsets;

/** A QR code of fixed size (version 3, level M: 29 modules a side, up to 42 characters), enough for an address on the home network. */
final class Qr {
    static final int N = 29;
    private static final int DATA = 44, ECC = 26;

    private final boolean[][] dark = new boolean[N][N], fixed = new boolean[N][N];       // [row][column]

    private Qr() { }

    static boolean[][] of(String text) { return of(text, -1); }

    /** Mask from 0 to 7, or -1 for the one that is easiest to read. */
    static boolean[][] of(String text, int mask) {
        byte[] s = text.getBytes(StandardCharsets.ISO_8859_1);
        if (s.length > DATA - 2) throw new IllegalArgumentException("too long");
        int[] w = new int[DATA + ECC];
        int n = 0;
        // four bits "bytes follow", eight for how many, the text, four of end: everything sits half a byte late
        w[0] = 0x40 | s.length >> 4;
        w[1] = (s.length & 15) << 4;
        for (n = 0; n < s.length; n++) {
            int b = s[n] & 255;
            w[n + 1] |= b >> 4;
            w[n + 2] = (b & 15) << 4;
        }
        for (int i = s.length + 2, k = 0; i < DATA; i++, k++) w[i] = k % 2 == 0 ? 0xEC : 0x11;
        correct(w);
        int best = mask, least = Integer.MAX_VALUE;
        if (mask < 0) for (int m = 0; m < 8; m++) {
            int p = draw(w, m).penalty();
            if (p < least) { least = p; best = m; }
        }
        return draw(w, best).dark;
    }

    // ---------- Reed-Solomon ----------

    private static int times(int a, int b) {
        int r = 0;
        for (int i = 7; i >= 0; i--) {
            r = r << 1 ^ (r >> 7) * 0x11D;
            r ^= (b >> i & 1) * a;
        }
        return r;
    }

    private static void correct(int[] w) {
        int[] g = new int[ECC];
        g[ECC - 1] = 1;
        int root = 1;
        for (int i = 0; i < ECC; i++) {
            for (int j = 0; j < ECC; j++) g[j] = times(g[j], root) ^ (j + 1 < ECC ? g[j + 1] : 0);
            root = times(root, 2);
        }
        int[] r = new int[ECC];
        for (int i = 0; i < DATA; i++) {
            int f = w[i] ^ r[0];
            System.arraycopy(r, 1, r, 0, ECC - 1);
            r[ECC - 1] = 0;
            for (int j = 0; j < ECC; j++) r[j] ^= times(g[j], f);
        }
        System.arraycopy(r, 0, w, DATA, ECC);
    }

    // ---------- drawing ----------

    private void put(int row, int col, boolean on) { dark[row][col] = on; fixed[row][col] = true; }

    private static Qr draw(int[] w, int mask) {
        Qr q = new Qr();
        for (int i = 0; i < N; i++) { q.put(6, i, i % 2 == 0); q.put(i, 6, i % 2 == 0); }
        int[][] corners = {{3, 3}, {3, N - 4}, {N - 4, 3}};
        for (int[] c : corners) for (int y = -4; y <= 4; y++) for (int x = -4; x <= 4; x++) {
            int d = Math.max(Math.abs(x), Math.abs(y)), r = c[0] + y, k = c[1] + x;
            if (r >= 0 && r < N && k >= 0 && k < N) q.put(r, k, d != 2 && d != 4);
        }
        for (int y = -2; y <= 2; y++) for (int x = -2; x <= 2; x++) q.put(22 + y, 22 + x, Math.max(Math.abs(x), Math.abs(y)) != 1);

        // level M is 00, then the mask, each guarded by its own check bits and written twice
        int rem = mask;
        for (int i = 0; i < 10; i++) rem = rem << 1 ^ (rem >> 9) * 0x537;
        int f = (mask << 10 | rem) ^ 0x5412;
        for (int i = 0; i < 6; i++) q.put(i, 8, bit(f, i));
        q.put(7, 8, bit(f, 6));
        q.put(8, 8, bit(f, 7));
        q.put(8, 7, bit(f, 8));
        for (int i = 9; i < 15; i++) q.put(8, 14 - i, bit(f, i));
        for (int i = 0; i < 8; i++) q.put(8, N - 1 - i, bit(f, i));
        for (int i = 8; i < 15; i++) q.put(N - 15 + i, 8, bit(f, i));
        q.put(N - 8, 8, true);

        int i = 0;
        for (int right = N - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            boolean up = (right + 1 & 2) == 0;
            for (int v = 0; v < N; v++) for (int j = 0; j < 2; j++) {
                int c = right - j, r = up ? N - 1 - v : v;
                if (q.fixed[r][c]) continue;
                boolean on = i < w.length * 8 && bit(w[i >> 3], 7 - (i & 7));
                i++;
                q.dark[r][c] = on ^ masked(mask, r, c);
            }
        }
        return q;
    }

    private static boolean bit(int x, int i) { return (x >> i & 1) != 0; }

    private static boolean masked(int m, int r, int c) {
        switch (m) {
            case 0: return (r + c) % 2 == 0;
            case 1: return r % 2 == 0;
            case 2: return c % 3 == 0;
            case 3: return (r + c) % 3 == 0;
            case 4: return (r / 2 + c / 3) % 2 == 0;
            case 5: return r * c % 2 + r * c % 3 == 0;
            case 6: return (r * c % 2 + r * c % 3) % 2 == 0;
            default: return ((r + c) % 2 + r * c % 3) % 2 == 0;
        }
    }

    /** Long runs, blocks, shapes like a corner mark and an uneven share of dark make a code harder to read. */
    private int penalty() {
        int p = 0, on = 0;
        for (int a = 0; a < 2; a++) for (int i = 0; i < N; i++) {
            int run = 0, seen = 0;
            for (int j = 0; j < N; j++) {
                boolean d = a == 0 ? dark[i][j] : dark[j][i];
                run = j > 0 && d == (a == 0 ? dark[i][j - 1] : dark[j - 1][i]) ? run + 1 : 1;
                if (run == 5) p += 3; else if (run > 5) p++;
                seen = (seen << 1 | (d ? 1 : 0)) & 0x7FF;
                if (j >= 10 && (seen == 0x5D0 || seen == 0x05D)) p += 40;
                if (a == 0 && d) on++;
            }
        }
        for (int r = 0; r < N - 1; r++) for (int c = 0; c < N - 1; c++) if (dark[r][c] == dark[r][c + 1] && dark[r][c] == dark[r + 1][c] && dark[r][c] == dark[r + 1][c + 1]) p += 3;
        return p + Math.abs(on * 20 - N * N * 10) / (N * N) * 10;
    }
}
