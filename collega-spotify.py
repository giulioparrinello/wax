"""
Collega Wax al tuo account Spotify. Si esegue una volta sola, dal PC.

    python collega-spotify.py --device <indirizzo della stick>:5555 [--adb C:/percorso/adb.exe]

Prima crea un'app su https://developer.spotify.com/dashboard con questo Redirect URI:
    http://127.0.0.1:8888/callback
Il Client ID e' pubblico; il Client Secret non serve e non viene mai chiesto.

Lo script apre la pagina di consenso di Spotify nel browser (PKCE) e manda alla TV, via adb,
il Client ID e il permesso ottenuto. Non li stampa e non li salva sul PC.
Per scollegare: aggiungi --logout
"""
import argparse
import base64
import hashlib
import http.server
import json
import re
import secrets
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import webbrowser

PORT = 8888
REDIRECT = f"http://127.0.0.1:{PORT}/callback"
SCOPES = "user-read-currently-playing user-read-playback-state user-modify-playback-state"
WAIT = 180                                              # seconds to finish the login in the browser


def b64(b):
    return base64.urlsafe_b64encode(b).rstrip(b"=").decode()


def send(a, *extras):
    """Hands the values to the app. Through stdin, so that they do not show in the list of processes."""
    line = "am broadcast -a wax.turntable.CONFIG -n wax.turntable/.ConfigReceiver " + " ".join(extras)
    try:
        r = subprocess.run([a.adb, "-s", a.device, "shell"], input=line + "\nexit\n", capture_output=True, text=True, timeout=30)
    except FileNotFoundError:
        sys.exit(f"adb non trovato: {a.adb}. Indica il percorso con --adb")
    except subprocess.TimeoutExpired:
        sys.exit("La TV non risponde. E' accesa e collegata alla stessa rete?")
    if 'data="ok"' not in r.stdout:
        sys.exit("La TV non ha accettato i dati. Wax e' installato e adb e' autorizzato?\n" + (r.stderr.strip() or "Nessuna risposta dall'app."))


def login(client):
    verifier, state = b64(secrets.token_bytes(64)), secrets.token_urlsafe(16)
    got = {}

    class Handler(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            u = urllib.parse.urlparse(self.path)
            q = urllib.parse.parse_qs(u.query)
            if u.path != "/callback" or q.get("state", [""])[0] != state:       # someone else's request: ignore it
                self.send_error(404)
                return
            got["code"], got["error"] = q.get("code", [None])[0], q.get("error", [None])[0]
            msg = "Fatto. Puoi chiudere questa scheda." if got["code"] else "Accesso annullato. Puoi chiudere questa scheda."
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.end_headers()
            self.wfile.write(f"<body style='background:#000;color:#f3e7d3;font:24px sans-serif;display:grid;place-items:center;height:95vh'>{msg}".encode())

        def log_message(self, *args):
            pass

    try:
        srv = http.server.HTTPServer(("127.0.0.1", PORT), Handler)
    except OSError:
        sys.exit(f"La porta {PORT} e' occupata da un altro programma: chiudilo e riprova.")
    srv.timeout = 1
    webbrowser.open("https://accounts.spotify.com/authorize?" + urllib.parse.urlencode({
        "client_id": client, "response_type": "code", "redirect_uri": REDIRECT, "scope": SCOPES, "state": state,
        "code_challenge_method": "S256", "code_challenge": b64(hashlib.sha256(verifier.encode()).digest())}))
    print("Ho aperto Spotify nel browser: accedi e accetta.")
    end = time.monotonic() + WAIT
    while not got and time.monotonic() < end:
        srv.handle_request()
    srv.server_close()
    if not got:
        sys.exit("Tempo scaduto: nessun accesso in 3 minuti. Riprova.")
    if not got["code"]:
        sys.exit(f"Accesso non riuscito: {got['error']}")
    body = urllib.parse.urlencode({"grant_type": "authorization_code", "code": got["code"], "redirect_uri": REDIRECT, "client_id": client, "code_verifier": verifier}).encode()
    try:
        with urllib.request.urlopen(urllib.request.Request("https://accounts.spotify.com/api/token", data=body), timeout=15) as r:
            return json.load(r)["refresh_token"]
    except urllib.error.HTTPError as e:
        sys.exit(f"Spotify ha rifiutato la richiesta ({e.code}). Controlla Client ID e Redirect URI.")
    except (urllib.error.URLError, KeyError):
        sys.exit("Spotify non risponde. Riprova tra poco.")


def main():
    ap = argparse.ArgumentParser(description="Collega Wax a Spotify")
    ap.add_argument("--device", required=True, help="indirizzo della stick, per esempio 192.168.1.50:5555")
    ap.add_argument("--client-id", help="Client ID della tua app Spotify (chiesto se manca)")
    ap.add_argument("--adb", default="adb")
    ap.add_argument("--logout", action="store_true", help="scollega l'account")
    a = ap.parse_args()
    if a.logout:
        send(a, "--es spotify_logout 1")
        print("Scollegato.")
        return
    client = (a.client_id or input("Client ID della tua app Spotify: ")).strip()
    if not re.fullmatch(r"[0-9a-f]{32}", client):
        sys.exit("Il Client ID ha 32 caratteri, da 0 a 9 e da a fino a f.")
    token = login(client)
    if not re.fullmatch(r"[\w.\-]+", token):
        sys.exit("Risposta inattesa da Spotify.")
    send(a, f"--es spotify_client {client}", f"--es spotify_refresh {token}")
    print("Wax e' collegato a Spotify.")


if __name__ == "__main__":
    main()
