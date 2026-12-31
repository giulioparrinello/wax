package wax.turntable;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Spotify Web API: reads what you are listening to on any device and controls it (needs Premium).
 * Everyone uses the client id of their own Spotify app; only that and the refresh token are kept, never a secret.
 * Every method talks to the network: call them from Player's thread only.
 */
final class Spotify {
    static final class State {
        boolean ok, active, playing, denied;
        String id, title, artist, albumId, artUrl;
        int track = 1, disc = 1, total = 1;
        long progress, duration;
    }

    /** A record: where each song starts and ends on its side, from 0 (rim) to 1 (label). */
    static final class Album {
        final Map<String, float[][]> bands = new LinkedHashMap<>();
        final Map<String, Integer> index = new LinkedHashMap<>();
    }

    static final String ACCOUNTS = "https://accounts.spotify.com";
    private static final long SIDE = 24 * 60_000L;               // what fits on one side of an LP

    private final Context c;
    private String access, accessFor;
    private long accessUntil, waitUntil;

    Spotify(Context c) { this.c = c.getApplicationContext(); }

    static boolean connected(Context c) {
        SharedPreferences p = Options.prefs(c);
        return p.getString("sp_client", null) != null && p.getString("sp_refresh", null) != null;
    }

    /** Ends a login begun on a phone. Null when it worked, otherwise "network" or "refused". Not on the main thread. */
    static String login(Context c, String client, String code, String verifier, String redirect) {
        try {
            HttpURLConnection h = (HttpURLConnection) new URL(ACCOUNTS + "/api/token").openConnection();
            try {
                h.setRequestMethod("POST");
                h.setConnectTimeout(5000);
                h.setReadTimeout(8000);
                body(h, "application/x-www-form-urlencoded", "grant_type=authorization_code&code=" + URLEncoder.encode(code, "UTF-8") + "&redirect_uri=" + URLEncoder.encode(redirect, "UTF-8")
                        + "&client_id=" + URLEncoder.encode(client, "UTF-8") + "&code_verifier=" + URLEncoder.encode(verifier, "UTF-8"));
                int status = h.getResponseCode();
                if (status >= 500 || status == 429) return "network";
                if (status != 200) return "refused";
                String refresh = new JSONObject(read(h.getInputStream())).getString("refresh_token");
                Options.prefs(c).edit().putString("sp_client", client).putString("sp_refresh", refresh).commit();
                return null;
            } finally {
                h.disconnect();
            }
        } catch (org.json.JSONException e) {
            return "refused";
        } catch (Exception e) {
            return "network";
        }
    }

    /** Milliseconds Spotify asked us to stay quiet for. */
    long waiting() { return Math.max(0, waitUntil - SystemClock.elapsedRealtime()); }

    // ---------- reading ----------

    State state() {
        State s = new State();
        try {
            Reply r = call("GET", "/me/player?additional_types=episode", null);
            s.ok = r.code == 200 || r.code == 204;
            s.denied = r.code == 401 || r.code == 403;
            if (r.code != 200 || r.body == null || r.body.isEmpty()) return s;
            JSONObject j = new JSONObject(r.body), it = j.optJSONObject("item");
            s.active = true;
            s.playing = j.optBoolean("is_playing");
            s.progress = j.optLong("progress_ms");
            if (it == null) return s;
            song(it, s);
        } catch (NotConnected e) {
            s.denied = true;
        } catch (Exception ignored) {
            // no network: try again at the next round
        }
        return s;
    }

    /** The next song in the queue; null when Spotify does not say. */
    State queued() {
        try {
            Reply r = call("GET", "/me/player/queue", null);
            JSONArray q = r.code == 200 ? new JSONObject(r.body).optJSONArray("queue") : null;
            if (q == null || q.length() == 0) return null;
            State s = new State();
            song(q.getJSONObject(0), s);
            return s.id == null || s.id.isEmpty() ? null : s;
        } catch (Exception e) {
            return null;
        }
    }

    private static void song(JSONObject it, State s) throws Exception {
        s.id = it.optString("id", it.optString("uri"));
        if (s.id.isEmpty() || s.id.equals("null")) s.id = it.optString("uri");       // files of your own have no id
        s.title = it.optString("name");
        s.duration = it.optLong("duration_ms");
        s.track = it.optInt("track_number", 1);
        s.disc = it.optInt("disc_number", 1);
        JSONArray as = it.optJSONArray("artists");
        StringBuilder b = new StringBuilder();
        for (int i = 0; as != null && i < as.length() && i < 3; i++) b.append(i > 0 ? ", " : "").append(as.getJSONObject(i).optString("name"));
        JSONObject al = it.optJSONObject("album");
        if (al != null) {
            s.albumId = al.optString("id", null);
            s.total = Math.max(s.track, al.optInt("total_tracks", 1));
        } else {
            al = it.optJSONObject("show");                                            // podcast
            if (al != null && b.length() == 0) b.append(al.optString("name"));
        }
        s.artist = b.toString();
        if (al != null) s.artUrl = image(al.optJSONArray("images"));
    }

    /** The largest cover that is not over 640 pixels. */
    private static String image(JSONArray a) {
        String best = null;
        int w0 = 0;
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            int w = o.optInt("width", 640);
            if (best == null || w > w0 && w <= 640 || w0 > 640 && w < w0) { best = o.optString("url", null); w0 = w; }
        }
        return best;
    }

    Bitmap cover(String url) {
        if (url == null) return null;
        try {
            HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
            h.setConnectTimeout(5000);
            h.setReadTimeout(8000);
            try (InputStream in = h.getInputStream()) { return BitmapFactory.decodeStream(in); } finally { h.disconnect(); }
        } catch (Exception e) {
            return null;
        }
    }

    /** The songs of the record laid out on its sides by their real length. Null if Spotify does not say. */
    Album album(String id) {
        if (id == null) return null;
        try {
            Reply r = call("GET", "/albums/" + id + "/tracks?limit=50", null);
            if (r.code != 200) return null;
            JSONArray a = new JSONObject(r.body).getJSONArray("items");
            int n = a.length();
            if (n == 0) return null;
            long total = 0;
            for (int i = 0; i < n; i++) total += a.getJSONObject(i).optLong("duration_ms");
            int sides = Math.max(1, (int) Math.ceil(total / (double) SIDE));
            long each = total / sides;
            Album al = new Album();
            for (int from = 0, side = 0; from < n; side++) {
                int to = from;
                long len = 0;
                while (to < n) {
                    long d = a.getJSONObject(to).optLong("duration_ms");
                    if (to > from && side < sides - 1 && len + d / 2 > each) break;
                    len += d;
                    to++;
                }
                float used = Math.min(1, Math.max(0.55f, len / (float) SIDE)), x = 0;       // short sides leave a wide run-out
                float[][] b = new float[to - from][];
                for (int i = from; i < to; i++) {
                    float w = used * a.getJSONObject(i).optLong("duration_ms") / Math.max(1, len);
                    b[i - from] = new float[]{x, x + w};
                    x += w;
                }
                for (int i = from; i < to; i++) {
                    String t = a.getJSONObject(i).optString("id");
                    al.bands.put(t, b);
                    al.index.put(t, i - from);
                }
                from = to;
            }
            return al;
        } catch (Exception e) {
            return null;
        }
    }

    // ---------- commands ----------

    boolean next() { return send("POST", "/me/player/next", null); }
    boolean previous() { return send("POST", "/me/player/previous", null); }
    boolean pause() { return send("PUT", "/me/player/pause", null); }

    /** Resumes; with no active device, moves the music to the first one there is, a television if possible. */
    boolean play() {
        if (send("PUT", "/me/player/play", null)) return true;
        try {
            Reply r = call("GET", "/me/player/devices", null);
            JSONArray ds = r.code == 200 ? new JSONObject(r.body).optJSONArray("devices") : null;
            String id = null;
            for (int i = 0; ds != null && i < ds.length(); i++) {
                JSONObject d = ds.getJSONObject(i);
                if (d.optBoolean("is_restricted")) continue;
                boolean tv = "TV".equalsIgnoreCase(d.optString("type"));
                if (id == null || tv) id = d.optString("id");
                if (tv) break;
            }
            return id != null && send("PUT", "/me/player", new JSONObject().put("device_ids", new JSONArray().put(id)).put("play", true).toString());
        } catch (Exception e) {
            return false;
        }
    }

    private boolean send(String method, String path, String json) {
        try {
            int c = call(method, path, json).code;
            return c >= 200 && c < 300;
        } catch (Exception e) {
            return false;
        }
    }

    // ---------- HTTP ----------

    private static final class NotConnected extends Exception { }

    private static final class Reply {
        int code;
        String body;
    }

    private Reply call(String method, String path, String json) throws Exception {
        if (waiting() > 0) { Reply r = new Reply(); r.code = 429; return r; }
        Reply r = request(method, path, json);
        if (r.code == 401) { access = null; r = request(method, path, json); }            // expired: once more with a new one
        return r;
    }

    private Reply request(String method, String path, String json) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL("https://api.spotify.com/v1" + path).openConnection();
        try {
            h.setRequestMethod(method);
            h.setConnectTimeout(5000);
            h.setReadTimeout(8000);
            h.setRequestProperty("Authorization", "Bearer " + token());
            if (!method.equals("GET")) body(h, "application/json", json == null ? "" : json);
            Reply r = new Reply();
            r.code = h.getResponseCode();
            if (r.code == 429) {
                int s = h.getHeaderFieldInt("Retry-After", 15);
                waitUntil = SystemClock.elapsedRealtime() + Math.max(1, s) * 1000L;
            }
            r.body = read(r.code >= 400 ? h.getErrorStream() : h.getInputStream());
            return r;
        } finally {
            h.disconnect();
        }
    }

    /** A valid access token, renewed shortly before it expires. A new login replaces it at once. */
    private String token() throws Exception {
        long now = SystemClock.elapsedRealtime();
        SharedPreferences p = Options.prefs(c);
        String client = p.getString("sp_client", null), refresh = p.getString("sp_refresh", null);
        if (client == null || refresh == null) throw new NotConnected();
        if (access != null && now < accessUntil && refresh.equals(accessFor)) return access;
        HttpURLConnection h = (HttpURLConnection) new URL(ACCOUNTS + "/api/token").openConnection();
        try {
            h.setRequestMethod("POST");
            h.setConnectTimeout(5000);
            h.setReadTimeout(8000);
            body(h, "application/x-www-form-urlencoded", "grant_type=refresh_token&refresh_token=" + URLEncoder.encode(refresh, "UTF-8") + "&client_id=" + URLEncoder.encode(client, "UTF-8"));
            int code = h.getResponseCode();
            String b = read(code >= 400 ? h.getErrorStream() : h.getInputStream());
            if (code != 200) {
                if (code == 400 && b != null && b.contains("invalid_grant") && refresh.equals(p.getString("sp_refresh", null))) {
                    p.edit().remove("sp_refresh").commit();                                // revoked: log in again from the PC
                    throw new NotConnected();
                }
                throw new IllegalStateException("token " + code);
            }
            JSONObject j = new JSONObject(b);
            access = j.getString("access_token");
            accessUntil = now + (j.optLong("expires_in", 3600) - 120) * 1000L;
            accessFor = refresh;
            String next = j.optString("refresh_token", "");
            if (!next.isEmpty() && !next.equals(refresh) && refresh.equals(p.getString("sp_refresh", null))) {
                p.edit().putString("sp_refresh", next).commit();
                accessFor = next;
            }
            return access;
        } finally {
            h.disconnect();
        }
    }

    private static void body(HttpURLConnection h, String type, String text) throws Exception {
        byte[] b = text.getBytes("UTF-8");
        h.setDoOutput(true);
        h.setRequestProperty("Content-Type", type);
        h.setFixedLengthStreamingMode(b.length);
        try (OutputStream o = h.getOutputStream()) { o.write(b); }
    }

    private static String read(InputStream in) throws Exception {
        if (in == null) return null;
        try (InputStream i = in) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = i.read(b)) > 0) o.write(b, 0, n);
            return o.toString("UTF-8");
        }
    }
}
