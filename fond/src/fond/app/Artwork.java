package fond.app;

import android.content.Context;
import android.graphics.*;
import android.util.Log;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import org.json.*;

/** Holt Cover (iTunes-Suche) bzw. Senderlogos (radio-browser.info) und speichert sie auf dem Tablet. */
final class Artwork {
    private final File dir;
    Artwork(Context c) { dir = new File(c.getCacheDir(), "art"); dir.mkdirs(); }

    /** Blockierend – nur im Hintergrund aufrufen. */
    Bitmap get(String artist, String title, String album, String station) {
        boolean radio = station != null && !station.isEmpty() && (title == null || title.isEmpty());
        String key = radio ? "r:" + station : "s:" + artist + "|" + (album != null && !album.isEmpty() ? album : title);
        File f = new File(dir, hash(key) + ".jpg");
        if (f.exists()) return f.length() == 0 ? null : BitmapFactory.decodeFile(f.getPath());
        try {
            String url = radio ? stationLogo(station) : cover(artist, title, album);
            if (url == null && !radio && station != null && !station.isEmpty()) url = stationLogo(station);
            Bitmap b = url == null ? null : BitmapFactory.decodeStream(open(url));
            if (b == null) { new FileOutputStream(f).close(); return null; }   // „nichts gefunden“ merken
            try (FileOutputStream o = new FileOutputStream(f)) { b.compress(Bitmap.CompressFormat.JPEG, 90, o); }
            return b;
        } catch (Exception e) { Log.w("FondArt", "Bild: " + e); return null; }   // offline: später erneut
    }

    private String cover(String artist, String title, String album) throws Exception {
        String term = (artist + " " + (album != null && !album.isEmpty() ? album : title)).trim();
        String entity = album != null && !album.isEmpty() ? "album" : "song";
        JSONArray r = new JSONObject(read("https://itunes.apple.com/search?media=music&limit=1&entity=" + entity + "&term=" + URLEncoder.encode(term, "UTF-8"))).getJSONArray("results");
        if (r.length() == 0 && entity.equals("album")) return cover(artist, title, null);
        if (r.length() == 0) return null;
        return r.getJSONObject(0).getString("artworkUrl100").replace("100x100bb", "600x600bb");
    }
    private String stationLogo(String station) throws Exception {
        JSONArray r = new JSONArray(read("https://de1.api.radio-browser.info/json/stations/byname/" + URLEncoder.encode(station, "UTF-8").replace("+", "%20") + "?limit=5&order=votes&reverse=true&hidebroken=true"));
        for (int i = 0; i < r.length(); i++) { String fav = r.getJSONObject(i).optString("favicon"); if (fav.startsWith("http")) return fav; }
        return null;
    }
    private static InputStream open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(5000); c.setReadTimeout(8000); c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "Fond/0.3");
        return c.getInputStream();
    }
    private static String read(String url) throws IOException {
        try (InputStream in = open(url)) { ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[8192]; int n; while ((n = in.read(b)) > 0) o.write(b, 0, n); return o.toString("UTF-8"); }
    }
    private static String hash(String s) {
        try { byte[] d = MessageDigest.getInstance("SHA-1").digest(s.getBytes("UTF-8")); StringBuilder sb = new StringBuilder(); for (int i = 0; i < 10; i++) sb.append(String.format("%02x", d[i])); return sb.toString(); }
        catch (Exception e) { return String.valueOf(s.hashCode()); }
    }
}
