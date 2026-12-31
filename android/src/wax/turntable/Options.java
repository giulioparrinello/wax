package wax.turntable;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Everything that can be customised, read from options.json (shared with the web preview), and what was chosen. */
final class Options {
    static final class Row {
        String id, label, section, zero;
        String[] values, names;
        int min, max;
        boolean range, colors;
        String[] labels, zeros;                              // Italian, English
        String[][] both;
    }

    static boolean italian = Locale.getDefault().getLanguage().equals("it");
    /** Whether somebody has chosen the language: the first time the app asks. */
    boolean spoken;

    final List<Row> rows = new ArrayList<>(), timer = new ArrayList<>();         // the menu, and the timer's own screen
    final List<String[]> sections = new ArrayList<>();          // id, label, and the label in both languages
    private final Map<String, String> now = new ConcurrentHashMap<>();
    private final Map<String, float[]> tints = new HashMap<>(), films = new HashMap<>();
    private final Map<String, Map<String, String>> presets = new HashMap<>();
    private final SharedPreferences prefs;

    Options(Context c) {
        prefs = prefs(c);
        try {
            JSONObject j;
            try (InputStream in = c.getAssets().open("options.json")) {
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                byte[] b = new byte[8192];
                int n;
                while ((n = in.read(b)) > 0) o.write(b, 0, n);
                j = new JSONObject(o.toString("UTF-8"));
            }
            JSONArray ss = j.getJSONArray("sections");
            for (int i = 0; i < ss.length(); i++) {
                JSONObject s = ss.getJSONObject(i);
                sections.add(new String[]{s.getString("id"), null, s.getString("it"), s.getString("en")});
                JSONArray rs = s.getJSONArray("rows");
                for (int k = 0; k < rs.length(); k++) rows.add(row(rs.getJSONObject(k), s.getString("id")));
            }
            JSONArray ts = j.getJSONArray("timer");
            for (int k = 0; k < ts.length(); k++) timer.add(row(ts.getJSONObject(k), "timer"));
            JSONObject d = j.getJSONObject("defaults");
            for (Iterator<String> it = d.keys(); it.hasNext(); ) {
                String k = it.next();
                now.put(k, prefs.getString("o_" + k, d.getString(k)));
            }
            JSONObject p = j.getJSONObject("presets");
            for (Iterator<String> it = p.keys(); it.hasNext(); ) {
                String k = it.next();
                JSONObject o = p.getJSONObject(k);
                Map<String, String> m = new HashMap<>();
                for (Iterator<String> i2 = o.keys(); i2.hasNext(); ) { String q = i2.next(); m.put(q, o.getString(q)); }
                presets.put(k, m);
            }
            JSONObject t = j.getJSONObject("tints");
            for (Iterator<String> it = t.keys(); it.hasNext(); ) {
                String k = it.next();
                JSONObject o = t.getJSONObject(k);
                for (Iterator<String> i2 = o.keys(); i2.hasNext(); ) { String q = i2.next(); tints.put(k + "." + q, floats(o.getJSONArray(q))); }
            }
            JSONObject f = j.getJSONObject("film");
            for (Iterator<String> it = f.keys(); it.hasNext(); ) { String k = it.next(); films.put(k, floats(f.getJSONArray(k))); }
        } catch (Exception e) {
            throw new IllegalStateException("options.json", e);
        }
        // a value saved by an older version may no longer exist
        for (Row r : rows) if (!r.range && index(r) < 0) now.put(r.id, r.values[0]);
        for (Row r : timer) if (index(r) < 0) now.put(r.id, r.values[r.id.equals("timer") ? 2 : 0]);
        spoken = prefs.contains("o_lang");
        if (!spoken) now.put("lang", Locale.getDefault().getLanguage().equals("it") ? "it" : "en");
        speak();
    }

    /** A stick cannot reach 60: asking for it changes nothing but the sharpness, which goes down. So there it is not offered. */
    void only30() {
        rows.removeIf(r -> r.id.equals("fps"));
        now.put("fps", "30");
    }

    /** Every label in the language chosen. */
    private void speak() {
        italian = "it".equals(get("lang"));
        int l = italian ? 0 : 1;
        for (String[] s : sections) s[1] = s[2 + l];
        for (List<Row> all : Arrays.asList(rows, timer)) for (Row r : all) {
            if (r.labels == null) continue;                      // see info()
            r.label = r.labels[l];
            if (r.range) r.zero = r.zeros[l]; else r.names = r.both[l];
        }
    }

    private static Row row(JSONObject r, String section) throws Exception {
        Row row = new Row();
        row.id = r.getString("id");
        row.labels = new String[]{r.getString("it"), r.getString("en")};
        row.section = section;
        row.colors = r.optBoolean("colors");
        JSONArray range = r.optJSONArray("range");
        if (range != null) {
            row.range = true;
            row.min = range.getInt(0);
            row.max = range.getInt(1);
            JSONArray z = r.optJSONArray("zero");
            row.zeros = z != null ? new String[]{z.getString(0), z.getString(1)} : new String[]{"Spenta", "Off"};
        } else {
            JSONArray v = r.getJSONArray("values");
            JSONObject names = r.getJSONObject("names");
            row.values = new String[v.length()];
            row.both = new String[2][v.length()];
            for (int q = 0; q < v.length(); q++) {
                row.values[q] = v.getString(q);
                for (int l = 0; l < 2; l++) row.both[l][q] = names.getJSONArray(row.values[q]).getString(l);
            }
        }
        return row;
    }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("wax", Context.MODE_PRIVATE); }

    private static float[] floats(JSONArray a) throws Exception {
        float[] f = new float[a.length()];
        for (int i = 0; i < f.length; i++) f[i] = (float) a.getDouble(i);
        return f;
    }

    /** A line that only tells something. */
    void info(String id, String label, String section, String text) {
        Row r = null;
        for (Row x : rows) if (x.id.equals(id)) r = x;
        if (r == null) {
            r = new Row();
            r.id = id;
            r.label = label;
            r.section = section;
            r.values = new String[]{"-"};
            rows.add(r);
            now.put(id, "-");
        }
        r.names = new String[]{text};
        boolean known = false;
        for (String[] s : sections) known |= s[0].equals(section);
        if (!known) sections.add(new String[]{section, label, label, label});
    }

    String get(String id) { return now.get(id); }

    boolean accepts(String id, String value) {
        for (List<Row> all : Arrays.asList(rows, timer)) for (Row r : all) {
            if (!r.id.equals(id)) continue;
            if (!r.range) { for (String v : r.values) if (v.equals(value)) return true; return false; }
            try { int n = Integer.parseInt(value); return n >= r.min && n <= r.max; } catch (NumberFormatException e) { return false; }
        }
        return false;
    }

    int num(String id) {
        try { return Integer.parseInt(now.get(id)); } catch (Exception e) { return 0; }
    }

    int index(Row r) {
        for (int i = 0; i < r.values.length; i++) if (r.values[i].equals(now.get(r.id))) return i;
        return -1;
    }

    float[] tint(String id, String value) {
        float[] f = tints.get(id + "." + value);
        return f != null ? f : new float[]{1, 1, 1};
    }

    float[] film(String value) { return films.get(value); }

    /** One step left or right. Numbers stop at the ends, words go round. */
    boolean step(Row r, int d) {
        if (r.range) {
            int n = num(r.id), m = Math.min(r.max, Math.max(r.min, n + d));
            if (m == n) return false;
            set(r.id, String.valueOf(m));
        } else {
            set(r.id, r.values[(index(r) + d + r.values.length) % r.values.length]);
        }
        return true;
    }

    void set(String id, String value) {
        SharedPreferences.Editor e = prefs.edit();
        put(e, id, value);
        if (id.equals("noise") || id.equals("weatherVol")) put(e, "sounds", "on");       // whoever touches them wants to hear them
        if (id.equals("preset")) {
            Map<String, String> p = presets.get(value);
            if (p != null) for (Map.Entry<String, String> x : p.entrySet()) put(e, x.getKey(), x.getValue());
            else for (String k : presets.get("candle").keySet()) put(e, k, prefs.getString("m_" + k, get(k)));       // the last mood of one's own comes back
        } else if (presets.get("candle").containsKey(id)) {
            put(e, "preset", "custom");
            for (String k : presets.get("candle").keySet()) e.putString("m_" + k, get(k));
        }
        e.apply();
        if (id.equals("lang")) { spoken = true; speak(); }
    }

    private void put(SharedPreferences.Editor e, String id, String value) {
        now.put(id, value);
        e.putString("o_" + id, value);
    }
}
