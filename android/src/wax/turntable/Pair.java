package wax.turntable;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Connects Spotify from a phone: while its screen is open, the television serves one small page to the home network, behind a
 * one-time code that only the screen shows. The phone sends the client id and, after the login, the address where Spotify left it.
 * That address is worth nothing without the verifier, which never leaves the television, and neither do the tokens.
 */
final class Pair {
    static final int WAITING = 0, OPENED = 1, LOGIN = 2, CHECKING = 3;
    private static final int PORT = 8765, TRIES = 30;
    private static final long OPEN_FOR = 15 * 60_000L;
    private static final String REDIRECT = "http://127.0.0.1:8888/callback", LETTERS = "23456789abcdefghjkmnpqrstuvwxyz";
    private static final Pattern CODE = Pattern.compile("[?&]code=([^&#\\s]+)"), STATE = Pattern.compile("[?&]state=([^&#\\s]+)");

    interface Listener {
        /** On the main thread. */
        void onPairStage(int stage);
        void onPaired();
        void onPairExpired();
    }

    final String address;                                // without http://, to be typed if the camera does not help
    final boolean[][] qr;
    private final Context c;
    private final Listener listener;
    private final ServerSocket server;
    private final String host, code;
    private final long until = SystemClock.elapsedRealtime() + OPEN_FOR;
    private final ExecutorService work = Executors.newFixedThreadPool(6);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SecureRandom random = new SecureRandom();
    private volatile boolean closed;
    private final AtomicInteger wrong = new AtomicInteger();
    private String client, verifier, state;              // guarded by this
    private boolean done;

    /** Null when the television is not on a network. */
    static Pair open(Context c, Listener l) {
        try {
            InetAddress a = address();
            return a == null ? null : new Pair(c.getApplicationContext(), l, a);
        } catch (IOException e) {
            return null;
        }
    }

    private Pair(Context c, Listener l, InetAddress a) throws IOException {
        this.c = c;
        listener = l;
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(true);
        try { s.bind(new InetSocketAddress(a, PORT), 16); } catch (IOException busy) { s.close(); s = new ServerSocket(0, 16, a); }
        server = s;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 6; i++) b.append(LETTERS.charAt(random.nextInt(LETTERS.length())));
        code = b.toString();
        host = a.getHostAddress() + ":" + s.getLocalPort();
        address = host + "/" + code;
        qr = Qr.of("http://" + address);
        String known = Options.prefs(c).getString("sp_client", null);
        if (known != null) begin(known);
        Thread t = new Thread(this::listen, "wax-pair");
        t.setDaemon(true);
        t.start();
        main.postDelayed(this::expire, OPEN_FOR);
    }

    /** The address of this television at home: private IPv4, the cable or Wi-Fi before anything else. */
    private static InetAddress address() throws IOException {
        InetAddress best = null;
        for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!n.isUp() || n.isLoopback() || n.isPointToPoint()) continue;
            boolean home = n.getName().startsWith("wlan") || n.getName().startsWith("eth");
            for (InetAddress a : Collections.list(n.getInetAddresses())) if (a instanceof Inet4Address && a.isSiteLocalAddress() && (best == null || home)) best = a;
        }
        return best;
    }

    void close() {
        closed = true;
        main.removeCallbacksAndMessages(null);
        try { server.close(); } catch (IOException ignored) { }
        work.shutdown();
    }

    private void expire() { if (!closed) { close(); listener.onPairExpired(); } }

    private void tell(int stage) { main.post(() -> { if (!closed) listener.onPairStage(stage); }); }

    // ---------- the login ----------

    private synchronized void begin(String id) {
        client = id;
        verifier = secret(48);
        state = secret(16);
    }

    private String secret(int bytes) {
        byte[] b = new byte[bytes];
        random.nextBytes(b);
        return b64(b);
    }

    private static String b64(byte[] b) { return Base64.encodeToString(b, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP); }

    private synchronized JSONObject state() throws Exception {
        JSONObject j = new JSONObject().put("done", done).put("redirect", REDIRECT);
        if (client == null) return j;
        String challenge = b64(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        return j.put("client", client).put("login", Spotify.ACCOUNTS + "/authorize?response_type=code&client_id=" + client
                + "&redirect_uri=http%3A%2F%2F127.0.0.1%3A8888%2Fcallback&scope=user-read-currently-playing%20user-read-playback-state%20user-modify-playback-state"
                + "&code_challenge_method=S256&code_challenge=" + challenge + "&state=" + state);
    }

    /** What the phone was left with, whole or without its beginning. Answers with the reason when it is no good. */
    private synchronized String finish(String text) {
        if (done) return null;
        if (client == null) return "client";
        Matcher k = CODE.matcher(text), s = STATE.matcher(text);
        if (text.contains("accounts.spotify.com")) return "early";
        if (text.contains("error=access_denied")) return "denied";
        if (!k.find() || !s.find()) return "address";
        String given, from;
        try { given = URLDecoder.decode(k.group(1), "UTF-8"); from = URLDecoder.decode(s.group(1), "UTF-8"); } catch (Exception e) { return "address"; }
        if (!from.equals(state)) return "old";
        tell(CHECKING);
        String error = Spotify.login(c, client, given, verifier, REDIRECT);
        if (error == null) { done = true; return null; }
        tell(LOGIN);
        if (!error.equals("network")) begin(client);          // a code works once: the next try starts afresh
        return error;
    }

    // ---------- the page ----------

    private void listen() {
        while (!closed) {
            try {
                Socket s = server.accept();
                try { work.execute(() -> serve(s)); } catch (RuntimeException full) { s.close(); }
            } catch (IOException e) {
                if (!closed) SystemClock.sleep(200);
            }
        }
    }

    private void serve(Socket s) {
        try (Socket x = s) {
            x.setSoTimeout(5000);
            InputStream in = x.getInputStream();
            String head = head(in);
            if (head == null) return;
            String[] lines = head.split("\r\n"), first = lines[0].split(" ");
            String from = null;
            int length = 0;
            for (int i = 1; i < lines.length; i++) {
                int k = lines[i].indexOf(':');
                if (k < 0) continue;
                String name = lines[i].substring(0, k).trim(), v = lines[i].substring(k + 1).trim();
                if (name.equalsIgnoreCase("Host")) from = v;
                else if (name.equalsIgnoreCase("Content-Length")) try { length = Integer.parseInt(v); } catch (NumberFormatException e) { return; }
            }
            OutputStream out = x.getOutputStream();
            if (first.length < 2 || !host.equals(from) || length < 0 || length > 4096) { send(out, 404, "text/plain", new byte[0], null); return; }
            boolean post = first[0].equals("POST");
            String path = first[1].split("\\?")[0], root = "/" + code;
            if (!path.equals(root) && !path.startsWith(root + "/")) {
                if (!path.equals("/favicon.ico") && wrong.incrementAndGet() > TRIES) main.post(this::expire);       // someone is guessing
                send(out, 404, "text/plain", new byte[0], null);
                return;
            }
            String what = path.substring(root.length());
            if (what.isEmpty()) send(out, 302, "text/plain", new byte[0], root + "/");
            else if (what.equals("/") && !post) { send(out, 200, "text/html; charset=utf-8", asset("phone.html"), null); tell(ready() ? LOGIN : OPENED); }
            else if (what.equals("/font") && !post) send(out, 200, "font/ttf", asset("Archivo.ttf"), null);
            else if (what.equals("/state") && !post) json(out, state());
            else if (what.equals("/client") && post) {
                String id = body(in, length).trim().toLowerCase();
                if (!id.matches("[0-9a-f]{32}")) { json(out, new JSONObject().put("error", "client")); return; }
                begin(id);
                tell(LOGIN);
                json(out, state());
            } else if (what.equals("/address") && post) {
                String error = finish(body(in, length).trim());
                json(out, error == null ? state() : state().put("error", error));
                if (error == null) main.postDelayed(() -> { if (!closed) { close(); listener.onPaired(); } }, 600);       // the phone reads its last answer first
            } else send(out, 404, "text/plain", new byte[0], null);
        } catch (Exception ignored) {
            // the phone went away: it will ask again
        }
    }

    private synchronized boolean ready() { return client != null; }

    private static String head(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int last = 0, ch;
        while ((ch = in.read()) >= 0) {
            b.write(ch);
            last = last << 8 | ch;
            if (last == 0x0D0A0D0A) return b.toString("ISO-8859-1");
            if (b.size() > 16384) return null;
        }
        return null;
    }

    private static String body(InputStream in, int length) throws IOException {
        byte[] b = new byte[length];
        int n = 0, k;
        while (n < length && (k = in.read(b, n, length - n)) > 0) n += k;
        return new String(b, 0, n, StandardCharsets.UTF_8);
    }

    private byte[] asset(String name) throws IOException {
        try (InputStream in = c.getAssets().open(name)) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
            return o.toByteArray();
        }
    }

    private static void json(OutputStream out, JSONObject j) throws IOException, JSONException {
        send(out, 200, "application/json", j.toString().getBytes(StandardCharsets.UTF_8), null);
    }

    private static void send(OutputStream out, int status, String type, byte[] body, String to) throws IOException {
        String h = "HTTP/1.1 " + status + (status == 200 ? " OK" : status == 302 ? " Found" : " Not Found") + "\r\nContent-Type: " + type + "\r\nContent-Length: " + body.length
                + "\r\nConnection: close\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nX-Frame-Options: DENY\r\nReferrer-Policy: no-referrer"
                + "\r\nContent-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; font-src 'self'; connect-src 'self'; base-uri 'none'; form-action 'none'"
                + (to == null ? "" : "\r\nLocation: " + to) + "\r\n\r\n";
        out.write(h.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }
}
