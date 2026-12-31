"""
Preview of Wax in the browser:  python anteprima.py   then open http://localhost:8123/web/

It listens only on this computer and serves only the preview. During a Spotify login it also opens port 8888
for three minutes, the address Spotify sends you back to, and hands the answer to the page.
"""
import http.server
import threading
import time
import urllib.parse
from pathlib import Path

ROOT, PORT, LOGIN_PORT, WAIT = Path(__file__).parent, 8123, 8888, 180
HOSTS = {f"localhost:{PORT}", f"127.0.0.1:{PORT}"}
busy = threading.Lock()
state = {"srv": None, "back": ""}


class Login(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        u = urllib.parse.urlparse(self.path)
        if u.path != "/callback":
            self.send_error(404)
            return
        self.send_response(302)
        self.send_header("Location", f"http://{state['back']}/web/?{u.query}")
        self.end_headers()
        self.server.done = True

    def log_message(self, *a):
        pass


def wait_login(srv):
    end = time.monotonic() + WAIT
    while not srv.done and time.monotonic() < end:
        srv.handle_request()
    srv.server_close()
    with busy:
        state["srv"] = None


class Page(http.server.SimpleHTTPRequestHandler):
    extensions_map = {**http.server.SimpleHTTPRequestHandler.extensions_map, ".js": "text/javascript"}

    def __init__(self, *a, **k):
        super().__init__(*a, directory=str(ROOT), **k)

    def allowed(self):
        return self.headers.get("Host") in HOSTS

    def do_GET(self):
        path = urllib.parse.unquote(urllib.parse.urlparse(self.path).path)
        if path in ("/", "/web"):
            self.send_response(302)
            self.send_header("Location", "/web/")
            self.end_headers()
        elif self.allowed() and ".." not in path and path.startswith(("/web/", "/shaders/")):
            super().do_GET()
        else:
            self.send_error(404)

    def do_HEAD(self):
        self.send_error(405)

    def do_POST(self):
        host = self.headers.get("Host")
        if self.path != "/spotify/listen" or not self.allowed() or self.headers.get("Origin") != f"http://{host}":
            self.send_error(404)
            return
        code = 204
        with busy:
            state["back"] = host
            if state["srv"] is None:
                try:
                    srv = http.server.HTTPServer(("127.0.0.1", LOGIN_PORT), Login)
                    srv.timeout, srv.done = 1, False
                    state["srv"] = srv
                    threading.Thread(target=wait_login, args=(srv,), daemon=True).start()
                except OSError:
                    code = 409
        self.send_response(code)
        self.end_headers()

    def end_headers(self):
        self.send_header("Cache-Control", "no-cache")
        super().end_headers()

    def log_message(self, *a):
        pass


if __name__ == "__main__":
    # Windows lets two programs share a port unless told otherwise
    http.server.HTTPServer.allow_reuse_address = False
    http.server.ThreadingHTTPServer.allow_reuse_address = False
    print(f"http://localhost:{PORT}/web/")
    http.server.ThreadingHTTPServer(("127.0.0.1", PORT), Page).serve_forever()
