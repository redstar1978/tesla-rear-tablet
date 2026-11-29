package fond.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.util.Base64;
import android.util.Log;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import org.json.*;

/** Spotify Web API: PKCE-Anmeldung, Suche, Bibliothek, Wiedergabe auf dem „Tesla Media Player“. Alle Aufrufe blockierend. */
final class Spotify {
    static final String TAG = "FondSpotify";
    static final String CLIENT = Config.SPOTIFY_CLIENT_ID;
    static final String REDIRECT = Config.APP_ID + "://callback";
    static final String SCOPES = "user-read-playback-state user-modify-playback-state user-read-currently-playing user-read-recently-played playlist-read-private";

    /** Ein Treffer: Titel, Album, Playlist oder Künstler. */
    static final class Item {
        String type, name, sub, uri, image;
        Item(String type, String name, String sub, String uri, String image) { this.type = type; this.name = name; this.sub = sub; this.uri = uri; this.image = image; }
    }

    private final File store, imgDir;
    private String access, refresh, verifier, state; private long expires;

    Spotify(Context c) {
        store = new File(c.getFilesDir(), "spotify.json");
        imgDir = new File(c.getCacheDir(), "spimg"); imgDir.mkdirs();
        try { JSONObject o = new JSONObject(read(store)); access = o.optString("access", null); refresh = o.optString("refresh", null); expires = o.optLong("expires"); }
        catch (Exception e) { }
    }
    boolean loggedIn() { return refresh != null; }
    void logout() { access = refresh = null; store.delete(); }

    // ── Anmeldung (Authorization Code + PKCE) ────────────────────────────
    Uri authUri() {
        byte[] b = new byte[48]; new SecureRandom().nextBytes(b);
        verifier = Base64.encodeToString(b, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        byte[] s = new byte[12]; new SecureRandom().nextBytes(s);
        state = Base64.encodeToString(s, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        String challenge;
        try { challenge = Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes("US-ASCII")), Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING); }
        catch (Exception e) { throw new RuntimeException(e); }
        return Uri.parse("https://accounts.spotify.com/authorize").buildUpon()
                .appendQueryParameter("client_id", CLIENT).appendQueryParameter("response_type", "code")
                .appendQueryParameter("redirect_uri", REDIRECT).appendQueryParameter("code_challenge_method", "S256")
                .appendQueryParameter("code_challenge", challenge).appendQueryParameter("scope", SCOPES)
                .appendQueryParameter("state", state).build();
    }
    /** Rückruf <Paketname>://callback?code=…&state=… verarbeiten. */
    void finishLogin(Uri cb) throws Exception {
        if (cb.getQueryParameter("error") != null) throw new Exception("Spotify-Anmeldung abgelehnt");
        if (state == null || !state.equals(cb.getQueryParameter("state"))) throw new Exception("Spotify-Anmeldung ungültig – bitte erneut versuchen");
        token("grant_type=authorization_code&code=" + enc(cb.getQueryParameter("code")) + "&redirect_uri=" + enc(REDIRECT)
                + "&client_id=" + CLIENT + "&code_verifier=" + enc(verifier));
    }
    private void token(String body) throws Exception {
        HttpURLConnection c = open("https://accounts.spotify.com/api/token");
        c.setRequestMethod("POST"); c.setDoOutput(true); c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        try (OutputStream o = c.getOutputStream()) { o.write(body.getBytes("UTF-8")); }
        if (c.getResponseCode() != 200) { String err = readAll(c.getErrorStream()); Log.w(TAG, "Token: " + err); if (c.getResponseCode() == 400) logout(); throw new Exception("Spotify-Anmeldung abgelaufen – bitte neu anmelden"); }
        JSONObject j = new JSONObject(readAll(c.getInputStream()));
        access = j.getString("access_token");
        if (j.has("refresh_token")) refresh = j.getString("refresh_token");
        expires = System.currentTimeMillis() + j.optLong("expires_in", 3600) * 1000 - 60000;
        try (FileOutputStream o = new FileOutputStream(store)) {
            o.write(new JSONObject().put("access", access).put("refresh", refresh).put("expires", expires).toString().getBytes("UTF-8"));
        }
    }
    private String bearer() throws Exception {
        if (refresh == null) throw new Exception("Nicht bei Spotify angemeldet");
        if (access == null || System.currentTimeMillis() > expires) token("grant_type=refresh_token&refresh_token=" + enc(refresh) + "&client_id=" + CLIENT);
        return access;
    }

    // ── Web API ──────────────────────────────────────────────────────────
    private JSONObject api(String method, String path, JSONObject body) throws Exception {
        for (int attempt = 0; attempt < 2; attempt++) {
            HttpURLConnection c = open("https://api.spotify.com/v1" + path);
            c.setRequestMethod(method); c.setRequestProperty("Authorization", "Bearer " + bearer());
            if (body != null) { c.setDoOutput(true); c.setRequestProperty("Content-Type", "application/json"); try (OutputStream o = c.getOutputStream()) { o.write(body.toString().getBytes("UTF-8")); } }
            else if (!"GET".equals(method)) { c.setDoOutput(true); c.setFixedLengthStreamingMode(0); }
            int code = c.getResponseCode();
            if (code == 401 && attempt == 0) { access = null; continue; }
            if (code == 204 || code == 202) return new JSONObject();
            if (code >= 300) { String err = readAll(c.getErrorStream()); Log.w(TAG, method + " " + path + " → " + code + " " + err); throw new Exception(message(code, err)); }
            String s = readAll(c.getInputStream()); return s.isEmpty() ? new JSONObject() : new JSONObject(s);
        }
        throw new Exception("Spotify antwortet nicht");
    }
    private static String message(int code, String err) {
        if (code == 404) return "Spotify: Tesla Media Player nicht gefunden – im Auto einmal Spotify öffnen";
        if (code == 403) return "Spotify: Aktion nicht erlaubt (Premium nötig?)";
        if (code == 429) return "Spotify: zu viele Anfragen, kurz warten";
        return "Spotify-Fehler " + code;
    }

    /** Suche nach Titeln, Künstlern, Alben und Playlists. */
    Map<String, List<Item>> search(String q) throws Exception {
        JSONObject r = api("GET", "/search?type=track,artist,album,playlist&limit=8&q=" + enc(q), null);
        Map<String, List<Item>> out = new LinkedHashMap<>();
        out.put("Titel", items(r.optJSONObject("tracks"), "track"));
        out.put("Künstler", items(r.optJSONObject("artists"), "artist"));
        out.put("Alben", items(r.optJSONObject("albums"), "album"));
        out.put("Playlists", items(r.optJSONObject("playlists"), "playlist"));
        return out;
    }
    List<Item> myPlaylists() throws Exception { return items(api("GET", "/me/playlists?limit=30", null), "playlist"); }
    List<Item> recent() throws Exception {
        JSONArray a = api("GET", "/me/player/recently-played?limit=30", null).optJSONArray("items");
        List<Item> out = new ArrayList<>(); Set<String> seen = new HashSet<>();
        if (a != null) for (int i = 0; i < a.length(); i++) {
            JSONObject t = a.getJSONObject(i).optJSONObject("track"); if (t == null) continue;
            Item it = item(t, "track"); if (it != null && seen.add(it.uri)) out.add(it);
        }
        return out;
    }
    private List<Item> items(JSONObject page, String type) throws Exception {
        List<Item> out = new ArrayList<>();
        JSONArray a = page == null ? null : page.optJSONArray("items");
        if (a != null) for (int i = 0; i < a.length(); i++) { if (a.isNull(i)) continue; Item it = item(a.getJSONObject(i), type); if (it != null) out.add(it); }
        return out;
    }
    private static Item item(JSONObject o, String type) throws Exception {
        String name = o.optString("name"), uri = o.optString("uri"), sub = "", img = null;
        if (uri.isEmpty()) return null;
        JSONArray imgs = o.optJSONArray("images");
        if ("track".equals(type)) {
            JSONObject al = o.optJSONObject("album"); if (al != null) imgs = al.optJSONArray("images");
            JSONArray ar = o.optJSONArray("artists"); if (ar != null && ar.length() > 0) sub = ar.getJSONObject(0).optString("name");
        } else if ("album".equals(type)) {
            JSONArray ar = o.optJSONArray("artists"); if (ar != null && ar.length() > 0) sub = ar.getJSONObject(0).optString("name");
        } else if ("playlist".equals(type)) {
            JSONObject ow = o.optJSONObject("owner"); if (ow != null) sub = ow.optString("display_name");
        } else sub = "Künstler";
        if (imgs != null && imgs.length() > 0) {   // ein mittelgroßes Bild wählen
            img = imgs.getJSONObject(0).optString("url");
            for (int i = 0; i < imgs.length(); i++) { int w = imgs.getJSONObject(i).optInt("width"); if (w >= 200 && w <= 400) img = imgs.getJSONObject(i).optString("url"); }
        }
        return new Item(type, name, sub, uri, img);
    }

    /** Id des Tesla Media Player (Typ „Automobile“), sonst des aktiven Geräts. */
    String teslaDevice() throws Exception {
        JSONArray d = api("GET", "/me/player/devices", null).optJSONArray("devices");
        String active = null;
        if (d != null) for (int i = 0; i < d.length(); i++) {
            JSONObject o = d.getJSONObject(i);
            if ("Automobile".equalsIgnoreCase(o.optString("type")) || o.optString("name").toLowerCase(Locale.ROOT).contains("tesla")) return o.optString("id");
            if (o.optBoolean("is_active")) active = o.optString("id");
        }
        if (active != null) return active;
        throw new Exception("Spotify: Tesla Media Player nicht gefunden – im Auto einmal Spotify öffnen");
    }
    /** Titel einzeln oder Album/Playlist/Künstler als Kontext im Tesla abspielen. */
    void play(Item it) throws Exception {
        String dev = teslaDevice();
        JSONObject body = new JSONObject();
        if ("track".equals(it.type)) body.put("uris", new JSONArray().put(it.uri)); else body.put("context_uri", it.uri);
        api("PUT", "/me/player/play?device_id=" + enc(dev), body);
    }
    /** Cover des gerade laufenden Titels (oder null). */
    String currentCover() throws Exception {
        JSONObject r = api("GET", "/me/player/currently-playing", null);
        JSONObject t = r.optJSONObject("item"); if (t == null) return null;
        Item it = item(t, "track"); return it == null ? null : it.image;
    }

    // ── Bilder ───────────────────────────────────────────────────────────
    Bitmap image(String url) {
        if (url == null) return null;
        File f = new File(imgDir, Integer.toHexString(url.hashCode()) + ".jpg");
        try {
            if (!f.exists()) { try (InputStream in = open(url).getInputStream(); FileOutputStream o = new FileOutputStream(f)) { byte[] b = new byte[16384]; int n; while ((n = in.read(b)) > 0) o.write(b, 0, n); } }
            return BitmapFactory.decodeFile(f.getPath());
        } catch (Exception e) { f.delete(); return null; }
    }

    // ── Hilfen ───────────────────────────────────────────────────────────
    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection(); c.setConnectTimeout(6000); c.setReadTimeout(10000); return c;
    }
    private static String enc(String s) { try { return URLEncoder.encode(s, "UTF-8").replace("+", "%20"); } catch (Exception e) { return s; } }
    private static String readAll(InputStream in) throws IOException {
        if (in == null) return "";
        try (InputStream i = in) { ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[8192]; int n; while ((n = i.read(b)) > 0) o.write(b, 0, n); return o.toString("UTF-8"); }
    }
    private static String read(File f) throws IOException { try (FileInputStream in = new FileInputStream(f)) { return readAll(in); } }
}
