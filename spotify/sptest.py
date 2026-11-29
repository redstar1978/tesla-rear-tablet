# Spotify-Test: PKCE-Login (ohne Client-Secret), dann Geräteliste abfragen.
import base64, hashlib, http.server, json, os, secrets, sys, urllib.parse, urllib.request  # noqa
CLIENT = os.environ.get("SPOTIFY_CLIENT_ID", "")  # Client-ID der eigenen Spotify-Developer-App
REDIRECT = "http://127.0.0.1:8888/callback"
SCOPES = "user-read-playback-state user-modify-playback-state user-read-currently-playing user-read-recently-played playlist-read-private"
TOKEN = os.path.expanduser("~/.config/tesla-ble/spotify-token.json")

def post(url, data):
    req = urllib.request.Request(url, urllib.parse.urlencode(data).encode(), {"Content-Type": "application/x-www-form-urlencoded"})
    return json.load(urllib.request.urlopen(req, timeout=20))

def api(method, path, token, body=None):
    req = urllib.request.Request("https://api.spotify.com/v1" + path, json.dumps(body).encode() if body is not None else None,
                                 {"Authorization": "Bearer " + token, "Content-Type": "application/json"}, method=method)
    try:
        r = urllib.request.urlopen(req, timeout=20); raw = r.read(); return r.status, json.loads(raw) if raw else None
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()[:400]

if sys.argv[1] == "login":
    verifier = secrets.token_urlsafe(64)
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).decode().rstrip("=")
    state = secrets.token_urlsafe(16)
    url = "https://accounts.spotify.com/authorize?" + urllib.parse.urlencode({"client_id": CLIENT, "response_type": "code",
        "redirect_uri": REDIRECT, "code_challenge_method": "S256", "code_challenge": challenge, "scope": SCOPES, "state": state})
    print("AUTH_URL", url, flush=True)
    class H(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            q = urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query)
            ok = q.get("state", [""])[0] == state and "code" in q
            self.send_response(200); self.send_header("Content-Type", "text/html; charset=utf-8"); self.end_headers()
            self.wfile.write(("<h2>Fond: Spotify-Anmeldung %s. Fenster kann geschlossen werden.</h2>" % ("erfolgreich" if ok else "fehlgeschlagen")).encode())
            if ok:
                tok = post("https://accounts.spotify.com/api/token", {"grant_type": "authorization_code", "code": q["code"][0],
                           "redirect_uri": REDIRECT, "client_id": CLIENT, "code_verifier": verifier})
                os.makedirs(os.path.dirname(TOKEN), exist_ok=True)
                with open(TOKEN, "w") as f: json.dump(tok, f)
                os.chmod(TOKEN, 0o600)
                print("TOKEN_OK scopes=", tok.get("scope"), flush=True)
            else:
                print("LOGIN_FAILED", q.get("error"), flush=True)
            raise SystemExit
        def log_message(self, *a): pass
    try: http.server.HTTPServer(("127.0.0.1", 8888), H).serve_forever()
    except SystemExit: pass
else:
    tok = json.load(open(TOKEN))["access_token"]
    if sys.argv[1] == "devices":
        print(api("GET", "/me/player/devices", tok))
        print(api("GET", "/me/player", tok))
    elif sys.argv[1] == "me":
        print(api("GET", "/me", tok))
    elif sys.argv[1] == "play":   # play <device_id> <spotify-uri>
        print(api("PUT", "/me/player/play?device_id=" + sys.argv[2], tok, {"uris": [sys.argv[3]]}))
    elif sys.argv[1] == "search":
        st, r = api("GET", "/search?" + urllib.parse.urlencode({"q": sys.argv[2], "type": "track", "limit": 3}), tok)
        print(st, [(t["name"], t["artists"][0]["name"], t["uri"]) for t in r["tracks"]["items"]] if st == 200 else r)
