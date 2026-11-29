package fond.app;

import android.app.Activity;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.text.TextUtils;
import android.util.Log;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;

/**
 * Fond – Rücksitz-Oberfläche nach dem Vorbild des Tesla-Rücksitzdisplays (Model Y):
 * Innenraum-Rendering im Vollbild, kleine Statuszeile, Power-Knopf auf der Mittelkonsole,
 * Sitzheizungen an den Rändern, schwarze Symbolleiste unten, Karten für Klima / Sitze / Medien.
 */
public class MainActivity extends Activity implements Car.UI {
    static final String VIN = Config.VIN, TAG = "Fond";
    static final String KEY_ACTION = "com.jancar.services.action.key.event";

    // ── Tesla-Farbwelt ───────────────────────────────────────────────────
    static int CARD, CARD2, TXT, SUB, ICON, HAIR, STATUS;
    static final int BLUE = 0xFF3E6AE1, RED = 0xFFE82127, GREEN = 0xFF12B76A,
            DOCK = 0xFF000000, DOCK_ICON = 0xFF9A9A9E, DOCK_TXT = 0xFFF2F2F2;
    static boolean dark, overrideFor; static int override;   // 0 = automatisch, 1 = hell, 2 = dunkel
    static boolean wantDark() { return override == 0 ? night() : override == 2; }
    static void theme(boolean d) {
        dark = d;
        if (d) { CARD = 0xFF1E1E20; CARD2 = 0xFF2A2A2D; TXT = 0xFFEEEEEE; SUB = 0xFF9A9AA0; ICON = 0xFFD8D8DB; HAIR = 0xFF333336; STATUS = 0xFFB9BABE; }
        else   { CARD = 0xFFFFFFFF; CARD2 = 0xFFF2F2F2; TXT = 0xFF171A20; SUB = 0xFF5C5E62; ICON = 0xFF393C41; HAIR = 0xFFE3E3E3; STATUS = 0xFF393C41; }
    }
    /** Dunkel zwischen Sonnenuntergang und Sonnenaufgang am konfigurierten Standort (Config.LAT / Config.LON). */
    static boolean night() {
        Calendar c = Calendar.getInstance();
        double[] rs = sun(c.get(Calendar.DAY_OF_YEAR), Config.LAT, Config.LON);
        double utc = c.get(Calendar.HOUR_OF_DAY) + c.get(Calendar.MINUTE) / 60.0 - (c.get(Calendar.ZONE_OFFSET) + c.get(Calendar.DST_OFFSET)) / 3600000.0;
        utc = (utc + 24) % 24;
        return utc < rs[0] - 0.25 || utc > rs[1] + 0.25;
    }
    static double[] sun(int doy, double lat, double lon) {   // Sonnenauf-/untergang UTC (NOAA-Näherung)
        double g = 2 * Math.PI / 365 * (doy - 1);
        double eq = 229.18 * (0.000075 + 0.001868 * Math.cos(g) - 0.032077 * Math.sin(g) - 0.014615 * Math.cos(2 * g) - 0.040849 * Math.sin(2 * g));
        double decl = 0.006918 - 0.399912 * Math.cos(g) + 0.070257 * Math.sin(g) - 0.006758 * Math.cos(2 * g) + 0.000907 * Math.sin(2 * g) - 0.002697 * Math.cos(3 * g) + 0.00148 * Math.sin(3 * g);
        double la = Math.toRadians(lat);
        double ha = Math.toDegrees(Math.acos(Math.cos(Math.toRadians(90.833)) / (Math.cos(la) * Math.cos(decl)) - Math.tan(la) * Math.tan(decl)));
        double noon = 720 - 4 * lon - eq;
        return new double[]{(noon - 4 * ha) / 60.0, (noon + 4 * ha) / 60.0};
    }

    // ── Schrift (Inter als freie Annäherung an Teslas „Universal Sans“) ──
    static Typeface REG, MED, LIGHT, SEMI;
    void fonts() {
        if (REG != null) return;
        try {
            REG = Typeface.createFromAsset(getAssets(), "fonts/Inter-Regular.ttf");
            MED = Typeface.createFromAsset(getAssets(), "fonts/Inter-Medium.ttf");
            LIGHT = Typeface.createFromAsset(getAssets(), "fonts/Inter-Light.ttf");
            SEMI = Typeface.createFromAsset(getAssets(), "fonts/Inter-SemiBold.ttf");
        } catch (Exception e) { REG = MED = LIGHT = SEMI = Typeface.SANS_SERIF; }
    }

    static final int[] SEAT_IDS = {Car.SEAT_FL, Car.SEAT_FR, Car.SEAT_RL, Car.SEAT_RC, Car.SEAT_RR};
    // Sitzmitten in der Draufsicht (top_*.png, 600×750) aus render/top.py
    static final float[][] TOP_SEATS = {{241, 313}, {359, 313}, {229, 485}, {300, 485}, {371, 485}};
    static final float[] CONSOLE = {640, 618};   // Mittelkonsole im Rückbank-Rendering (1280×690)

    Car car; Artwork art; Spotify spotify; final ExecutorService io = Executors.newSingleThreadExecutor(), net = Executors.newSingleThreadExecutor();
    final Handler h = new Handler(Looper.getMainLooper());
    static Car sharedCar; static Car.Climate lastState = new Car.Climate(); boolean recreating;
    Car.Climate state = lastState; long holdUntil; volatile int busy; String artKey = "";

    FrameLayout root, stage; View sheet; int sheetKind = -1;   // 0 Klima, 1 Sitze, 2 Medien
    TextView clock, outside, link, dockTemp, volText, miniTitle, miniArtist;
    ImageView miniCover; Glyph power, miniPlay; SeatButton rearL, rearR; View mini, dot;
    // Karten-Elemente (nur solange eine Karte offen ist)
    TextView cTemp, cState, mTitle, mArtist, mSource, mTime, mVol; ImageView mCover; Progress mProg; Glyph cPower, mPlay;
    TopView topView; final TextView[] keeperBtn = new TextView[4]; View keeperRow;
    Bitmap coverBmp;

    @Override protected void attachBaseContext(Context base) {
        android.content.res.Configuration cfg = new android.content.res.Configuration(base.getResources().getConfiguration());
        cfg.densityDpi = 160; cfg.fontScale = 1f; cfg.screenWidthDp = 1280; cfg.screenHeightDp = 800; cfg.smallestScreenWidthDp = 800;
        super.attachBaseContext(base.createConfigurationContext(cfg));
    }
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        fonts(); art = new Artwork(this); spotify = new Spotify(this); theme(wantDark());
        setContentView(build());
        try { if (sharedCar == null) sharedCar = new Car(getApplicationContext(), VIN, this); car = sharedCar; car.ui = this; }
        catch (Exception e) { msg("Schlüssel-Fehler: " + e.getMessage()); }
        if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != 0)
            requestPermissions(new String[]{android.Manifest.permission.ACCESS_FINE_LOCATION}, 1);
        registerReceiver(keys, new IntentFilter(KEY_ACTION));
        int k = getIntent().getIntExtra("sheet", -1); if (k >= 0) h.post(() -> openSheet(k));
        handleSpotifyCallback(getIntent());
    }
    @Override protected void onDestroy() { super.onDestroy(); try { unregisterReceiver(keys); } catch (Exception e) { } }
    @Override protected void onResume() { super.onResume(); h.removeCallbacks(stopCar); if (car != null) { car.start(); if (car.linked()) status("", true); } h.post(poll); h.post(tick); }
    @Override protected void onPause() { super.onPause(); h.removeCallbacks(poll); h.removeCallbacks(tick); if (car != null && !recreating) h.postDelayed(stopCar, 8000); }
    final Runnable stopCar = () -> { if (car != null) car.stop(); };
    void restyle() { recreating = true; lastState = state; getIntent().putExtra("sheet", sheetKind); recreate(); }
    @Override public void onBackPressed() { if (appsView != null) closeApps(); else closeSheet(); }
    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); handleSpotifyCallback(i); }
    /** Rücksprung aus der Spotify-Anmeldung (<Paketname>://callback). */
    void handleSpotifyCallback(Intent i) {
        android.net.Uri u = i == null ? null : i.getData();
        if (u == null || !getPackageName().equals(u.getScheme())) return;
        i.setData(null);
        net.submit(() -> {
            try { spotify.finishLogin(u); h.post(() -> { notice("Mit Spotify verbunden"); openSheet(3); }); }
            catch (Exception e) { msg(e.getMessage()); }
        });
    }

    // ── Tasten unter dem Display ─────────────────────────────────────────
    /** 240 Lüfter, 241 Sitzheizung, 242 Sitzverstellung, 243 Musik, 244 Apps, 245 Video, 246 Einstellungen. */
    final BroadcastReceiver keys = new BroadcastReceiver() { @Override public void onReceive(Context c, Intent i) {
        int key = i.getIntExtra("key_event_id", 0);
        Log.i(TAG, "Taste " + key);
        h.postDelayed(() -> {
            switch (key) {
                case 240: toggleSheet(0); break;
                case 241: toggleSheet(1); break;
                case 242: notice("Die Sitzbedienung von hinten ist deaktiviert."); break;
                case 243: toggleSheet(2); break;
                case 244: closeSheet(); showApps(); break;
                case 245: launch("com.google.android.youtube"); break;
                case 246: openSettings(); break;
            }
        }, 150);
    }};

    // ── Bausteine ────────────────────────────────────────────────────────
    int dp(float v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }
    TextView text(String s, float sp, int color, Typeface tf) {
        TextView t = new TextView(this); t.setText(s); t.setTextSize(sp); t.setTextColor(color); t.setTypeface(tf); t.setIncludeFontPadding(false); return t;
    }
    TextView line(float sp, int color, Typeface tf) { TextView t = text("", sp, color, tf); t.setSingleLine(true); t.setEllipsize(TextUtils.TruncateAt.END); return t; }
    static GradientDrawable round(int color, float r) { GradientDrawable g = new GradientDrawable(); g.setColor(color); g.setCornerRadius(r); return g; }
    LinearLayout row() { LinearLayout r = new LinearLayout(this); r.setGravity(Gravity.CENTER_VERTICAL); return r; }
    LinearLayout col() { LinearLayout r = new LinearLayout(this); r.setOrientation(LinearLayout.VERTICAL); return r; }
    LinearLayout.LayoutParams w(int width, int height) { return new LinearLayout.LayoutParams(width, height); }
    LinearLayout.LayoutParams wt(float weight) { return new LinearLayout.LayoutParams(0, -1, weight); }
    LinearLayout.LayoutParams m(LinearLayout.LayoutParams p, int l, int t, int r, int b) { p.setMargins(dp(l), dp(t), dp(r), dp(b)); return p; }
    FrameLayout.LayoutParams at(int x, int y, int width, int height) { FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(width, height); p.leftMargin = x; p.topMargin = y; return p; }
    Glyph glyph(int kind, float size, int color, View.OnClickListener l) { Glyph g = new Glyph(this, kind, size, color); if (l != null) g.setOnClickListener(l); return g; }
    Bitmap decode(int res) {
        BitmapFactory.Options o = new BitmapFactory.Options(); o.inScaled = false;
        Bitmap b = BitmapFactory.decodeResource(getResources(), res, o); b.setDensity(Bitmap.DENSITY_NONE); return b;
    }

    // ── Hauptansicht ─────────────────────────────────────────────────────
    View build() {
        root = new FrameLayout(this); root.setBackgroundColor(dark ? 0xFF050506 : 0xFFE9E9EA);
        stage = new FrameLayout(this);
        ImageView bg = new ImageView(this); bg.setImageBitmap(decode(dark ? R.drawable.rear_dark : R.drawable.rear_light));
        bg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        stage.addView(bg, new FrameLayout.LayoutParams(-1, -1));
        stage.setOnClickListener(v -> closeSheet());
        root.addView(stage, new FrameLayout.LayoutParams(1280, 690));

        // Statuszeile: Uhrzeit links, Außentemperatur rechts, Verbindung klein
        clock = text("", 17, STATUS, MED); stage.addView(clock, at(28, 18, -2, -2));
        LinearLayout tr = row();
        dot = new View(this); dot.setBackground(round(SUB, dp(4))); tr.addView(dot, w(dp(8), dp(8)));
        link = text("", 15, STATUS, REG); link.setPadding(dp(7), 0, dp(18), 0); tr.addView(link);
        outside = text("", 17, STATUS, MED); tr.addView(outside);
        FrameLayout.LayoutParams trp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END); trp.topMargin = dp(18); trp.rightMargin = dp(28);
        stage.addView(tr, trp);

        // Power-Knopf auf der Mittelkonsole
        power = glyph(Glyph.POWER, 15, ICON, v -> run(() -> car.climate(!state.on), () -> state.on = !state.on));
        stage.addView(power, at((int) CONSOLE[0] - 40, (int) CONSOLE[1] - 64, 80, 80));

        // Sitzheizungen hinten links / rechts an den Rändern (wie im Original)
        rearL = new SeatButton(this, false); rearL.setOnClickListener(v -> tapSeat(2));
        rearR = new SeatButton(this, true); rearR.setOnClickListener(v -> tapSeat(4));
        stage.addView(rearL, at(14, 404, 100, 100));
        stage.addView(rearR, at(1280 - 114, 404, 100, 100));

        // Mini-Player oben links
        LinearLayout mp = row(); mp.setBackground(round(dark ? 0xE61E1E20 : 0xF2FFFFFF, dp(14))); mp.setElevation(dp(6)); mp.setPadding(dp(10), dp(10), dp(10), dp(10));
        miniCover = new ImageView(this); miniCover.setScaleType(ImageView.ScaleType.CENTER_CROP); miniCover.setClipToOutline(true);
        miniCover.setBackground(round(CARD2, dp(8))); miniCover.setImageDrawable(new NoteDrawable());
        mp.addView(miniCover, w(dp(64), dp(64)));
        LinearLayout mt = col(); mt.setPadding(dp(12), 0, dp(6), 0);
        miniTitle = line(16, TXT, MED); miniArtist = line(14, SUB, REG); miniArtist.setPadding(0, dp(5), 0, 0);
        mt.addView(miniTitle); mt.addView(miniArtist);
        mp.addView(mt, new LinearLayout.LayoutParams(0, -2, 1));
        miniPlay = glyph(Glyph.PLAY, 13, TXT, v -> playPause());
        mp.addView(miniPlay, w(dp(64), dp(64)));
        mp.setOnClickListener(v -> openSheet(2));
        mini = mp; stage.addView(mp, at(24, 56, 400, 84));

        // Schwarze Symbolleiste (wie im Original)
        LinearLayout dock = row(); dock.setBackgroundColor(DOCK); dock.setPadding(dp(10), 0, dp(10), 0);
        dock.addView(glyph(Glyph.LEFT, 11, DOCK_ICON, v -> stepTemp(-0.5f)), w(dp(64), -1));
        dockTemp = text("–", 26, DOCK_TXT, MED); dockTemp.setGravity(Gravity.CENTER); dockTemp.setOnClickListener(v -> toggleSheet(0));
        dock.addView(dockTemp, w(dp(110), -1));
        dock.addView(glyph(Glyph.RIGHT, 11, DOCK_ICON, v -> stepTemp(0.5f)), w(dp(64), -1));
        // Klima, Sitze, Musik, Video, Apps liegen auf den Tasten unter dem Display – hier nur, was dort fehlt
        dock.addView(new View(this), wt(1));
        dock.addView(glyph(dark ? Glyph.SUN : Glyph.MOON, 15, DOCK_ICON, v -> { override = dark ? 1 : 2; overrideFor = night(); restyle(); }), w(dp(110), -1));
        dock.addView(new View(this), wt(1));
        dock.addView(repeating(glyph(Glyph.LEFT, 11, DOCK_ICON, null), () -> stepVolume(-VOL_STEP)), w(dp(64), -1));
        LinearLayout vc = col(); vc.setGravity(Gravity.CENTER);
        vc.addView(glyph(Glyph.SPEAKER, 13, DOCK_ICON, null), w(dp(80), dp(40)));
        volText = text("", 13, DOCK_ICON, REG); volText.setGravity(Gravity.CENTER); vc.addView(volText, w(dp(80), -2));
        dock.addView(vc, w(dp(80), -1));
        dock.addView(repeating(glyph(Glyph.RIGHT, 11, DOCK_ICON, null), () -> stepVolume(VOL_STEP)), w(dp(64), -1));
        root.addView(dock, at(0, 690, 1280, 110));
        render();
        return root;
    }

    // ── Karten (von unten einfahrend) ────────────────────────────────────
    void toggleSheet(int kind) { if (sheetKind == kind) closeSheet(); else openSheet(kind); }
    void closeSheet() {
        if (sheet == null) return;
        View s = sheet; sheet = null; sheetKind = -1; topView = null; keeperRow = null;
        s.animate().translationY(dp(500)).setDuration(180).withEndAction(() -> stage.removeView(s));
        mini.animate().alpha(1f).setDuration(150);
    }
    void openSheet(int kind) {
        if (sheet != null) { stage.removeView(sheet); sheet = null; }
        sheetKind = kind;
        LinearLayout card = col(); card.setBackground(round(CARD, dp(20))); card.setElevation(dp(16)); card.setClickable(true);
        card.setPadding(dp(32), dp(26), dp(32), dp(26));
        int height;
        if (kind == 0) { buildClimate(card); height = 420; }
        else if (kind == 1) { buildSeats(card); height = 650; }
        else if (kind == 3) { buildSearch(card); height = 666; }
        else { buildMedia(card); height = 470; }
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(kind == 1 ? 900 : kind == 3 ? 1200 : 1040, height,
                (kind == 3 ? Gravity.TOP : Gravity.BOTTOM) | Gravity.CENTER_HORIZONTAL);
        p.bottomMargin = dp(16); if (kind == 3) p.topMargin = dp(12);
        stage.addView(card, p); sheet = card;
        card.setTranslationY(dp(500)); card.animate().translationY(0).setDuration(220);
        mini.animate().alpha(kind == 2 || kind == 3 ? 0f : 1f).setDuration(150);
        render();
    }
    View header(String title) {
        LinearLayout r = row();
        r.addView(text(title, 24, TXT, MED), new LinearLayout.LayoutParams(0, -2, 1));
        r.addView(glyph(Glyph.CLOSE, 11, SUB, v -> closeSheet()), w(dp(56), dp(56)));
        return r;
    }

    void buildClimate(LinearLayout card) {
        card.addView(header("Klima"));
        LinearLayout body = row(); body.setGravity(Gravity.CENTER);
        // Temperatur im Stil der vorderen Klimasteuerung: ‹ 21,0° ›
        body.addView(glyph(Glyph.LEFT, 20, ICON, v -> stepTemp(-0.5f)), w(dp(120), dp(160)));
        LinearLayout tc = col(); tc.setGravity(Gravity.CENTER);
        cTemp = text("–", 88, TXT, LIGHT); cTemp.setGravity(Gravity.CENTER); tc.addView(cTemp);
        cState = text("", 17, SUB, REG); cState.setGravity(Gravity.CENTER); cState.setPadding(0, dp(8), 0, 0); tc.addView(cState);
        body.addView(tc, w(dp(330), -2));
        body.addView(glyph(Glyph.RIGHT, 20, ICON, v -> stepTemp(0.5f)), w(dp(120), dp(160)));
        cPower = glyph(Glyph.POWER, 22, ICON, v -> run(() -> car.climate(!state.on), () -> state.on = !state.on));
        body.addView(cPower, m(w(dp(120), dp(120)), 40, 0, 0, 0));
        card.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        // Klimamodus (nur im Stand) – „Hund“ bewusst nicht: schaltet das Tablet ab
        LinearLayout seg = row(); seg.setBackground(round(CARD2, dp(14))); seg.setPadding(dp(5), dp(5), dp(5), dp(5)); keeperRow = seg;
        String[] names = {"Aus", "Halten", "Camping"}; int[] modes = {0, 1, 3};
        for (int i = 0; i < 3; i++) {
            final int mode = modes[i]; TextView t = text(names[i], 19, SUB, MED); t.setGravity(Gravity.CENTER);
            t.setOnClickListener(v -> run(() -> car.keeper(mode), () -> { state.keeper = mode; if (mode > 0) state.on = true; }));
            keeperBtn[mode] = t; seg.addView(t, wt(1));
        }
        LinearLayout kr = row(); kr.addView(text("Klima halten", 18, SUB, REG), w(dp(200), -2)); kr.addView(seg, new LinearLayout.LayoutParams(0, dp(66), 1));
        card.addView(kr, w(-1, -2));
    }

    void buildSeats(LinearLayout card) {
        card.addView(header("Sitzheizung"));
        LinearLayout body = row(); body.setGravity(Gravity.CENTER_VERTICAL);
        topView = new TopView(this); topView.listener = this::tapSeat; topView.setBackground(round(CARD2, dp(16)));
        body.addView(topView, w(dp(470), -1));
        LinearLayout info = col(); info.setPadding(dp(36), 0, 0, 0);
        info.addView(text("Rücksitze antippen", 22, TXT, MED));
        info.addView(text("Jeder Tipp schaltet eine Stufe weiter:\n3 → 2 → 1 → aus", 17, SUB, REG), m(w(-1, -2), 0, 10, 0, 0));
        info.addView(text("Fahrer- und Beifahrersitz werden nur angezeigt.", 15, SUB, REG), m(w(-1, -2), 0, 22, 0, 0));
        TextView off = text("Alle aus", 19, TXT, MED); off.setGravity(Gravity.CENTER); off.setBackground(round(CARD2, dp(14)));
        off.setOnClickListener(v -> allOff());
        info.addView(off, m(w(dp(220), dp(70)), 0, 34, 0, 0));
        body.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    void buildMedia(LinearLayout card) {
        LinearLayout hr = (LinearLayout) header("Medien");
        TextView sp = text("Spotify durchsuchen", 17, 0xFFFFFFFF, MED); sp.setGravity(Gravity.CENTER);
        sp.setBackground(round(0xFF1DB954, dp(24))); sp.setPadding(dp(22), 0, dp(22), 0);
        sp.setOnClickListener(v -> openSheet(3));
        hr.addView(sp, hr.getChildCount() - 1, m(w(-2, dp(48)), 0, 0, 16, 0));
        card.addView(hr);
        LinearLayout body = row();
        mCover = new ImageView(this); mCover.setScaleType(ImageView.ScaleType.CENTER_CROP); mCover.setClipToOutline(true);
        mCover.setBackground(round(CARD2, dp(12)));
        if (coverBmp != null) mCover.setImageBitmap(coverBmp); else mCover.setImageDrawable(isVideo(state) ? new VideoDrawable() : new NoteDrawable());
        body.addView(mCover, w(dp(300), dp(300)));
        LinearLayout info = col(); info.setPadding(dp(36), 0, 0, 0);
        mSource = line(14, SUB, MED); info.addView(mSource);
        mTitle = line(30, TXT, MED); info.addView(mTitle, m(w(-1, -2), 0, 10, 0, 0));
        mArtist = line(19, SUB, REG); info.addView(mArtist, m(w(-1, -2), 0, 8, 0, 0));
        mProg = new Progress(this); info.addView(mProg, m(w(-1, dp(4)), 0, 24, 0, 0));
        mTime = text("", 14, SUB, REG); info.addView(mTime, m(w(-1, -2), 0, 8, 0, 0));
        LinearLayout ctl = row();
        ctl.addView(glyph(Glyph.PREV, 18, ICON, v -> run(() -> car.mediaPrev(), () -> { })), wt(1));
        mPlay = glyph(Glyph.PLAY, 22, TXT, v -> playPause());
        ctl.addView(mPlay, wt(1));
        ctl.addView(glyph(Glyph.NEXT, 18, ICON, v -> run(() -> car.mediaNext(), () -> { })), wt(1));
        info.addView(ctl, m(w(-1, dp(96)), 0, 6, 0, 0));
        LinearLayout vol = row(); vol.setBackground(round(CARD2, dp(14)));
        vol.addView(repeating(glyph(Glyph.MINUS, 13, ICON, null), () -> stepVolume(-VOL_STEP)), w(dp(96), -1));
        mVol = text("–", 22, TXT, REG); mVol.setGravity(Gravity.CENTER); vol.addView(mVol, new LinearLayout.LayoutParams(0, -2, 1));
        vol.addView(repeating(glyph(Glyph.PLUS, 13, ICON, null), () -> stepVolume(VOL_STEP)), w(dp(96), -1));
        info.addView(vol, m(w(-1, dp(70)), 0, 4, 0, 0));
        body.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    // ── Spotify-Suche ────────────────────────────────────────────────────
    LinearLayout results; EditText searchField; String lastQuery = ""; int searchSeq;
    void buildSearch(LinearLayout card) {
        searchField = new EditText(this); searchField.setHint("Titel, Künstler, Alben, Playlists"); searchField.setTextSize(22);
        searchField.setTypeface(REG); searchField.setTextColor(TXT); searchField.setHintTextColor(SUB); searchField.setSingleLine(true);
        searchField.setBackground(null); searchField.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        searchField.setOnEditorActionListener((v, a, e) -> { hideKeyboard(); return true; });
        searchField.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence c, int a, int b, int d) { }
            public void onTextChanged(CharSequence c, int a, int b, int d) { }
            public void afterTextChanged(android.text.Editable e) { h.removeCallbacks(doSearch); h.postDelayed(doSearch, 450); }
        });
        LinearLayout box = row(); box.setBackground(round(CARD2, dp(16))); box.setPadding(dp(8), 0, dp(12), 0);
        box.addView(glyph(Glyph.SEARCH, 13, SUB, null), w(dp(52), dp(64)));
        box.addView(searchField, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout head = row();
        head.addView(box, new LinearLayout.LayoutParams(0, dp(64), 1));
        head.addView(glyph(Glyph.CLOSE, 11, SUB, v -> { hideKeyboard(); closeSheet(); }), m(w(dp(64), dp(64)), 8, 0, 0, 0));
        card.addView(head);
        ScrollView sv = new ScrollView(this); results = col(); results.setPadding(0, dp(8), 0, dp(8));
        sv.addView(results); card.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        if (!spotify.loggedIn()) { showLogin(); return; }
        loadHome();
    }
    void hideKeyboard() {
        if (searchField == null) return;
        ((android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(searchField.getWindowToken(), 0);
        searchField.clearFocus();
    }
    void showLogin() {
        results.removeAllViews();
        LinearLayout c = col(); c.setGravity(Gravity.CENTER_HORIZONTAL); c.setPadding(0, dp(60), 0, 0);
        TextView hd = text("Mit Spotify verbinden", 26, TXT, MED); hd.setGravity(Gravity.CENTER); c.addView(hd, w(-1, -2));
        TextView t = text("Einmalig anmelden – danach startet die Suche Titel, Alben und Playlists direkt im Tesla.\nDas Tablet braucht dafür Internet (z. B. Handy-Hotspot).", 17, SUB, REG);
        t.setGravity(Gravity.CENTER); c.addView(t, m(w(-1, -2), 0, 14, 0, 0));
        TextView b = text("Bei Spotify anmelden", 19, 0xFFFFFFFF, MED); b.setGravity(Gravity.CENTER);
        b.setBackground(round(0xFF1DB954, dp(30))); b.setPadding(dp(40), 0, dp(40), 0);
        b.setOnClickListener(v -> {
            try { startActivity(new Intent(Intent.ACTION_VIEW, spotify.authUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
            catch (Exception e) { notice("Kein Browser gefunden"); }
        });
        c.addView(b, m(w(-2, dp(64)), 0, 30, 0, 0));
        results.addView(c, w(-1, -2));
    }
    final Runnable doSearch = () -> {
        if (searchField == null) return;
        String q = searchField.getText().toString().trim();
        Log.i(TAG, "Suche: '" + q + "' (vorher '" + lastQuery + "')");
        if (q.equals(lastQuery)) return; lastQuery = q;
        if (q.isEmpty()) { loadHome(); return; }
        final int seq = ++searchSeq;
        net.submit(() -> {
            try { Map<String, List<Spotify.Item>> r = spotify.search(q); Log.i(TAG, "Treffer: " + r.keySet() + " " + r.get("Titel").size());
                h.post(() -> { if (seq == searchSeq && results != null) showResults(r); }); }
            catch (Exception e) { Log.w(TAG, "Suche fehlgeschlagen", e); msg(e.getMessage()); }
        });
    };
    void loadHome() {
        final int seq = ++searchSeq;
        net.submit(() -> {
            Map<String, List<Spotify.Item>> r = new LinkedHashMap<>();
            try { r.put("Zuletzt gehört", spotify.recent()); } catch (Exception e) { msg(e.getMessage()); }
            try { r.put("Meine Playlists", spotify.myPlaylists()); } catch (Exception e) { msg(e.getMessage()); }
            h.post(() -> { if (seq == searchSeq && results != null) showResults(r); });
        });
    }
    void showResults(Map<String, List<Spotify.Item>> r) {
        results.removeAllViews();
        boolean any = false;
        for (Map.Entry<String, List<Spotify.Item>> e : r.entrySet()) {
            if (e.getValue().isEmpty()) continue; any = true;
            results.addView(text(e.getKey(), 20, TXT, MED), m(w(-1, -2), 4, 18, 0, 10));
            boolean tracks = e.getKey().equals("Titel");
            if (tracks) {   // Titel als Liste in zwei Spalten
                GridLayout g = new GridLayout(this); g.setColumnCount(2);
                for (Spotify.Item it : e.getValue()) g.addView(trackRow(it));
                results.addView(g);
            } else {        // Alben, Playlists, Künstler, Zuletzt gehört als Kachelreihe
                HorizontalScrollView hs = new HorizontalScrollView(this); hs.setHorizontalScrollBarEnabled(false);
                LinearLayout rowL = row(); rowL.setGravity(Gravity.TOP);
                for (Spotify.Item it : e.getValue()) rowL.addView(tile(it));
                hs.addView(rowL); results.addView(hs);
            }
        }
        if (!any) { TextView t = text("Keine Treffer", 18, SUB, REG); t.setGravity(Gravity.CENTER); results.addView(t, m(w(-1, -2), 0, 60, 0, 0)); }
    }
    View tile(Spotify.Item it) {
        LinearLayout c = col(); c.setPadding(0, 0, dp(18), 0);
        ImageView iv = new ImageView(this); iv.setScaleType(ImageView.ScaleType.CENTER_CROP); iv.setClipToOutline(true);
        iv.setBackground(round(CARD2, "artist".equals(it.type) ? dp(75) : dp(10)));
        c.addView(iv, w(dp(150), dp(150))); loadImage(iv, it.image);
        TextView n = line(16, TXT, MED); n.setText(it.name); c.addView(n, m(w(dp(150), -2), 0, 8, 0, 0));
        TextView sb = line(14, SUB, REG); sb.setText(typeLabel(it)); c.addView(sb, m(w(dp(150), -2), 0, 3, 0, 0));
        c.setOnClickListener(v -> playSpotify(it));
        return c;
    }
    View trackRow(Spotify.Item it) {
        LinearLayout r = row(); r.setPadding(dp(4), dp(6), dp(16), dp(6));
        ImageView iv = new ImageView(this); iv.setScaleType(ImageView.ScaleType.CENTER_CROP); iv.setClipToOutline(true); iv.setBackground(round(CARD2, dp(6)));
        r.addView(iv, w(dp(60), dp(60))); loadImage(iv, it.image);
        LinearLayout t = col(); t.setPadding(dp(14), 0, 0, 0);
        TextView n = line(17, TXT, MED); n.setText(it.name); t.addView(n);
        TextView sb = line(15, SUB, REG); sb.setText(it.sub); t.addView(sb, m(w(-1, -2), 0, 4, 0, 0));
        r.addView(t, w(dp(460), -2));
        r.setOnClickListener(v -> playSpotify(it));
        return r;
    }
    static String typeLabel(Spotify.Item it) {
        switch (it.type) { case "album": return "Album · " + it.sub; case "playlist": return "Playlist" + (it.sub.isEmpty() ? "" : " · " + it.sub); case "artist": return "Künstler"; default: return it.sub; }
    }
    void loadImage(ImageView iv, String url) {
        if (url == null) return;
        iv.setTag(url);
        net.submit(() -> { Bitmap b = spotify.image(url); h.post(() -> { if (b != null && url.equals(iv.getTag())) iv.setImageBitmap(b); }); });
    }
    void playSpotify(Spotify.Item it) {
        hideKeyboard();
        notice("Starte im Tesla: " + it.name);
        net.submit(() -> {
            try { spotify.play(it); h.postDelayed(() -> { closeSheet(); holdUntil = 0; h.post(poll); }, 600); }
            catch (Exception e) { msg(e.getMessage()); }
        });
    }

    // ── Hinweis, Apps, Einstellungen ─────────────────────────────────────
    View noticeView, appsView;
    void notice(String s) {
        if (noticeView != null) root.removeView(noticeView);
        TextView t = text(s, 24, TXT, MED); t.setGravity(Gravity.CENTER);
        t.setBackground(round(CARD, dp(18))); t.setElevation(dp(20)); t.setPadding(dp(40), dp(28), dp(40), dp(28));
        root.addView(t, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER)); noticeView = t;
        t.setAlpha(0f); t.animate().alpha(1f).setDuration(150);
        h.postDelayed(() -> { if (noticeView == t) t.animate().alpha(0f).setDuration(250).withEndAction(() -> { root.removeView(t); if (noticeView == t) noticeView = null; }); }, 3000);
    }
    void showApps() {
        if (appsView != null) { closeApps(); return; }
        FrameLayout dim = new FrameLayout(this); dim.setBackgroundColor(0xAA000000); dim.setOnClickListener(v -> closeApps());
        LinearLayout panel = col(); panel.setBackground(round(CARD, dp(20))); panel.setPadding(dp(28), dp(22), dp(28), dp(22)); panel.setClickable(true);
        panel.addView(text("Apps", 24, TXT, MED));
        GridLayout grid = new GridLayout(this); grid.setColumnCount(6);
        List<android.content.pm.ResolveInfo> apps = getPackageManager().queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
        Set<String> hide = new HashSet<>(Arrays.asList(getPackageName(), "com.android.launcher3", "com.autochips.carplayapp", "com.google.android.projection.sink"));
        List<android.content.pm.ResolveInfo> shown = new ArrayList<>();
        for (android.content.pm.ResolveInfo r : apps) if (!hide.contains(r.activityInfo.packageName)) shown.add(r);
        Collections.sort(shown, (a, b) -> a.loadLabel(getPackageManager()).toString().compareToIgnoreCase(b.loadLabel(getPackageManager()).toString()));
        for (android.content.pm.ResolveInfo r : shown) {
            LinearLayout cell = col(); cell.setGravity(Gravity.CENTER_HORIZONTAL); cell.setPadding(dp(8), dp(12), dp(8), dp(12));
            ImageView ic = new ImageView(this); ic.setImageDrawable(r.loadIcon(getPackageManager())); cell.addView(ic, w(dp(76), dp(76)));
            TextView lb = line(15, SUB, REG); lb.setText(r.loadLabel(getPackageManager())); lb.setGravity(Gravity.CENTER); lb.setPadding(0, dp(8), 0, 0);
            cell.addView(lb, w(dp(150), -2));
            final String pkg = r.activityInfo.packageName, cls = r.activityInfo.name;
            cell.setOnClickListener(v -> { closeApps(); startActivity(new Intent(Intent.ACTION_MAIN).setClassName(pkg, cls).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); });
            grid.addView(cell);
        }
        ScrollView sv = new ScrollView(this); sv.addView(grid); panel.addView(sv, new LinearLayout.LayoutParams(-1, -1));
        FrameLayout.LayoutParams pl = new FrameLayout.LayoutParams(-1, -1); pl.setMargins(dp(60), dp(50), dp(60), dp(50));
        dim.addView(panel, pl); root.addView(dim, new FrameLayout.LayoutParams(-1, -1)); appsView = dim;
    }
    void closeApps() { if (appsView != null) { root.removeView(appsView); appsView = null; } }
    void openSettings() {
        Intent i = getPackageManager().getLaunchIntentForPackage("com.jancar.settings");
        if (i == null) i = new Intent(android.provider.Settings.ACTION_SETTINGS);
        try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception e) { startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
    }
    void launch(String pkg) {
        Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
        if (i == null) { notice(pkg + " ist nicht installiert"); return; }
        startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    // ── Fahrzeugbefehle ──────────────────────────────────────────────────
    interface Cmd { void run() throws Exception; }
    void run(Cmd c, Runnable optimistic) {
        if (car == null || !car.linked()) { msg("Noch nicht mit dem Tesla verbunden"); return; }
        optimistic.run(); holdUntil = System.currentTimeMillis() + 4000; render();
        busy++;
        io.submit(() -> { try { c.run(); Log.i(TAG, "Befehl ok"); } catch (Exception e) { Log.w(TAG, "Befehl", e); msg(e.getMessage()); holdUntil = 0; } finally { busy--; } });
    }
    int seatLevel(int i) { Car.Climate c = state; int[] lv = {c.fl, c.fr, c.rl, c.rc, c.rr}; return Math.max(0, lv[i]); }
    void setSeat(int i, int v) { switch (i) { case 0: state.fl = v; break; case 1: state.fr = v; break; case 2: state.rl = v; break; case 3: state.rc = v; break; default: state.rr = v; } }
    void tapSeat(int i) {
        if (i < 2) { notice("Fahrer- und Beifahrersitz lassen sich hier nicht schalten."); return; }
        int next = seatLevel(i) == 0 ? 3 : seatLevel(i) - 1;            // wie im Tesla: 3 → 2 → 1 → aus
        int lvl = new int[]{Car.LVL_OFF, Car.LVL_LOW, Car.LVL_MED, Car.LVL_HIGH}[next];
        run(() -> car.seatHeater(SEAT_IDS[i], lvl), () -> setSeat(i, next));
    }
    void playPause() {
        final int st = state.playback;
        run(() -> { if (car.playPause(st)) msg("Wiedergabe war gestoppt – mit dem nächsten Titel neu gestartet."); },
            () -> state.playback = st == 1 ? 2 : 1);
    }
    void allOff() { run(() -> { for (int i = 2; i < 5; i++) car.seatHeater(SEAT_IDS[i], Car.LVL_OFF); }, () -> { for (int i = 2; i < 5; i++) setSeat(i, 0); }); }

    // Schnelle Tipps zusammenfassen: erst nach kurzer Pause einen einzigen Befehl senden
    float pendingTemp = Float.NaN; int pendingVol;
    final Runnable sendTemp = () -> { final float n = pendingTemp; pendingTemp = Float.NaN; run(() -> car.temps(n, n), () -> { }); };
    final Runnable sendVol = () -> { final int s = pendingVol; pendingVol = 0; if (s != 0) run(() -> car.volume(s), () -> { }); };
    void stepTemp(float d) {
        float t = !Float.isNaN(pendingTemp) ? pendingTemp : Float.isNaN(state.driverSet) ? 21 : state.driverSet;
        pendingTemp = Math.max(15f, Math.min(28f, t + d));
        state.driverSet = state.passengerSet = pendingTemp; holdUntil = System.currentTimeMillis() + 5000; render();
        h.removeCallbacks(sendTemp); h.postDelayed(sendTemp, 600);
    }
    /** Eine ganze Stufe auf Teslas Lautstärkeskala = 3 Feinschritte à 1/3. */
    static final int VOL_STEP = 3;
    /** Tippen löst einmal aus, Gedrückthalten wiederholt (nach 400 ms alle 180 ms). */
    View repeating(View v, Runnable action) {
        final Runnable[] loop = new Runnable[1];
        loop[0] = () -> { action.run(); h.postDelayed(loop[0], 180); };
        v.setOnTouchListener((view, e) -> {
            switch (e.getAction()) {
                case MotionEvent.ACTION_DOWN: view.setPressed(true); action.run(); h.postDelayed(loop[0], 400); return true;
                case MotionEvent.ACTION_UP: case MotionEvent.ACTION_CANCEL: view.setPressed(false); h.removeCallbacks(loop[0]); return true;
            }
            return true;
        });
        return v;
    }
    void stepVolume(int steps) {
        pendingVol += steps;
        if (!Float.isNaN(state.volume)) state.volume = Math.max(0, Math.min(Float.isNaN(state.volumeMax) ? 11 : state.volumeMax, state.volume + steps / 3f));
        holdUntil = System.currentTimeMillis() + 5000; render();
        h.removeCallbacks(sendVol); h.postDelayed(sendVol, 450);
    }

    final Runnable poll = new Runnable() { @Override public void run() {
        h.removeCallbacks(this);
        if (car != null && car.linked() && busy == 0 && System.currentTimeMillis() > holdUntil) io.submit(() -> {
            try { Car.Climate c = car.climate(); if (System.currentTimeMillis() > holdUntil) { state = c; lastState = c; h.post(MainActivity.this::render); } }
            catch (Exception e) { Log.w(TAG, "Zustand", e); msg(e.getMessage()); }
        });
        h.postDelayed(this, 6000);
    }};
    final Runnable tick = new Runnable() { @Override public void run() {
        clock.setText(String.format(Locale.GERMANY, "%tR", new Date())); renderProgress();
        if (override != 0 && night() != overrideFor) override = 0;
        if (wantDark() != dark) { restyle(); return; }
        h.postDelayed(this, 1000);
    }};

    // ── Anzeige ──────────────────────────────────────────────────────────
    static String deg(float t) { return Float.isNaN(t) ? "–" : String.format(Locale.GERMANY, "%.1f°", t); }
    void render() {
        Car.Climate c = state;
        outside.setText(Float.isNaN(c.outside) ? "" : String.format(Locale.GERMANY, "%.0f °C", c.outside));
        dockTemp.setText(deg(c.driverSet)); dockTemp.setTextColor(c.on ? DOCK_TXT : DOCK_ICON);
        volText.setText(Float.isNaN(c.volume) ? "" : String.format(Locale.GERMANY, "%.0f", c.volume));
        power.active = c.on; power.invalidate();
        rearL.level = seatLevel(2); rearR.level = seatLevel(4); rearL.invalidate(); rearR.invalidate();
        boolean radio = c.title.isEmpty() && !c.station.isEmpty();
        String title = !c.title.isEmpty() ? c.title : radio ? c.station : "";
        String sub = c.artist.isEmpty() ? (radio ? c.source : c.album) : c.artist;
        mini.setVisibility(title.isEmpty() ? View.GONE : View.VISIBLE);
        miniTitle.setText(title); miniArtist.setText(sub);
        miniPlay.active = c.playback == 1; miniPlay.invalidate();
        if (cTemp != null && sheetKind == 0) {
            cTemp.setText(deg(c.driverSet)); cTemp.setTextColor(c.on ? TXT : SUB);
            cState.setText(c.on ? "Klimaanlage an" + (Float.isNaN(c.inside) ? "" : String.format(Locale.GERMANY, " · innen %.0f °C", c.inside)) : "Klimaanlage aus");
            cPower.active = c.on; cPower.invalidate();
            if (keeperRow != null) ((View) keeperRow.getParent()).setVisibility(c.driving ? View.GONE : View.VISIBLE);
            for (int i = 0; i < 4; i++) {
                if (keeperBtn[i] == null) continue;
                boolean sel = c.keeper == i;
                keeperBtn[i].setBackground(sel ? round(i == 0 ? CARD : BLUE, dp(11)) : null);
                keeperBtn[i].setTextColor(sel ? (i == 0 ? TXT : 0xFFFFFFFF) : SUB);
            }
        }
        if (topView != null) { for (int i = 0; i < 5; i++) topView.level[i] = seatLevel(i); topView.invalidate(); }
        if (mTitle != null && sheetKind == 2) {
            mTitle.setText(title.isEmpty() ? "Keine Wiedergabe" : title);
            mArtist.setText(c.artist.isEmpty() ? (radio ? "" : c.album) : c.artist + (c.album.isEmpty() ? "" : " · " + c.album));
            String src = c.source; if (!c.station.isEmpty() && !radio) src = (src.isEmpty() ? "" : src + " · ") + c.station;
            mSource.setText(src.toUpperCase(Locale.GERMANY));
            mPlay.active = c.playback == 1; mPlay.invalidate();
            mVol.setText(Float.isNaN(c.volume) ? "–" : String.format(Locale.GERMANY, "Lautstärke %.0f", c.volume));
        }
        renderProgress();
        String key = c.artist + "|" + c.title + "|" + c.album + "|" + c.station;
        if (isVideo(c)) { if (!key.equals(artKey)) { artKey = key; setCover(null, true); } }
        else if (!key.equals(artKey) && !(c.title.isEmpty() && c.station.isEmpty())) {
            artKey = key; final Car.Climate cc = c;
            net.submit(() -> {
                Bitmap b = null;
                if (spotify.loggedIn() && !cc.title.isEmpty()) { try { b = spotify.image(spotify.currentCover()); } catch (Exception e) { } }
                if (b == null) b = art.get(cc.artist, cc.title, cc.album, cc.station);
                final Bitmap fb = b;
                h.post(() -> { if (key.equals(artKey)) { setCover(fb, false); if (fb == null) artKey = ""; } }); });
        }
    }
    void setCover(Bitmap b, boolean video) {
        coverBmp = b;
        if (b != null) miniCover.setImageBitmap(b); else miniCover.setImageDrawable(video ? new VideoDrawable() : new NoteDrawable());
        if (mCover != null) { if (b != null) mCover.setImageBitmap(b); else mCover.setImageDrawable(video ? new VideoDrawable() : new NoteDrawable()); }
    }
    static boolean isVideo(Car.Climate c) {
        String src = c.source.toLowerCase(Locale.ROOT);
        return src.contains(".") || src.contains("video") || src.contains("theater") || src.contains("youtube") || src.contains("netflix")
                || src.contains("disney") || src.contains("plex") || src.contains("jellyfin") || src.contains("twitch") || src.contains("prime")
                || c.title.matches(".*S\\d+\\s*[:E].*");
    }
    void renderProgress() {
        if (mProg == null || sheetKind != 2) return;
        Car.Climate c = state;
        if (c.duration <= 0 || c.elapsed < 0) { mProg.frac = -1; mProg.invalidate(); mTime.setText(""); return; }
        boolean ms = c.duration > 36000;
        long el = ms ? c.elapsed / 1000 : c.elapsed, du = ms ? c.duration / 1000 : c.duration;
        if (c.playback == 1) el += (System.currentTimeMillis() - c.at) / 1000;
        el = Math.min(el, du);
        mProg.frac = du > 0 ? (float) el / du : -1; mProg.invalidate();
        mTime.setText(String.format(Locale.GERMANY, "%d:%02d / %d:%02d", el / 60, el % 60, du / 60, du % 60));
    }
    @Override public void status(String s, boolean ok) { h.post(() -> { link.setText(ok ? "" : s); dot.setBackground(round(ok ? GREEN : 0xFFB0B0B4, dp(4))); if (ok) h.post(poll); }); }
    String lastMsg = ""; long lastMsgAt;
    void msg(String s) {
        if (s == null || s.isEmpty()) return;
        h.post(() -> { long now = SystemClock.uptimeMillis();
            if (s.equals(lastMsg) && now - lastMsgAt < 15000) return;
            lastMsg = s; lastMsgAt = now; notice(s); });
    }

    // ── Zeichnungen ──────────────────────────────────────────────────────
    static void waves(Canvas c, Paint p, float cx, float cy, float s) {
        for (int i = 0; i < 3; i++) {
            float x = cx + (i - 1) * s * 0.42f, y0 = cy - s * 0.5f, y1 = cy + s * 0.5f, seg = (y1 - y0) / 4;
            Path w = new Path(); w.moveTo(x, y1);
            for (int k = 0; k < 4; k++) w.quadTo(x + (k % 2 == 0 ? 1 : -1) * s * 0.15f, y1 - seg * (k + 0.5f), x, y1 - seg * (k + 1));
            c.drawPath(w, p);
        }
    }
    /** Sitzheizungs-Symbol: gefüllter Sitz im Profil (Kopfstütze, Lehne, Sitzfläche), drei Heizwellen, Stufenbalken. */
    static void seatGlyph(Canvas c, Paint p, float cx, float cy, float s, int level, boolean mirror, float d) { seatGlyph(c, p, cx, cy, s, level, mirror, d, ICON); }
    static void seatGlyph(Canvas c, Paint p, float cx, float cy, float s, int level, boolean mirror, float d, int base) {
        int col = level > 0 ? RED : base;
        c.save(); if (mirror) c.scale(-1, 1, cx, cy);
        float ox = cx - s * 0.30f;   // Sitz etwas nach links, Wellen rechts daneben
        p.setStyle(Paint.Style.FILL); p.setColor(col);
        // Kopfstütze (abgesetzt)
        c.save(); c.rotate(-16, ox - s * 0.50f, cy - s * 0.92f);
        c.drawRoundRect(ox - s * 0.70f, cy - s * 1.08f, ox - s * 0.30f, cy - s * 0.78f, s * 0.14f, s * 0.14f, p); c.restore();
        // Lehne (kräftig, nach hinten geneigt)
        Path back = new Path();
        back.moveTo(ox - s * 0.74f, cy - s * 0.62f); back.lineTo(ox - s * 0.34f, cy - s * 0.68f);
        back.lineTo(ox - s * 0.02f, cy + s * 0.20f); back.lineTo(ox - s * 0.48f, cy + s * 0.30f); back.close();
        p.setPathEffect(new CornerPathEffect(s * 0.16f)); c.drawPath(back, p);
        // Sitzfläche (dick, leicht ansteigend)
        Path seat = new Path();
        seat.moveTo(ox - s * 0.46f, cy + s * 0.22f); seat.lineTo(ox + s * 0.64f, cy + s * 0.12f);
        seat.lineTo(ox + s * 0.70f, cy + s * 0.52f); seat.lineTo(ox - s * 0.40f, cy + s * 0.60f); seat.close();
        c.drawPath(seat, p); p.setPathEffect(null);
        // Heizwellen über der Sitzfläche
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(Math.max(2f * d, s * 0.10f)); p.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 0; i < 3; i++) {
            float x = ox + s * (0.24f + i * 0.25f), y1 = cy - s * 0.04f, y0 = cy - s * 0.92f, seg = (y1 - y0) / 4;
            Path w = new Path(); w.moveTo(x, y1);
            for (int k = 0; k < 4; k++) w.quadTo(x + (k % 2 == 0 ? 1 : -1) * s * 0.09f, y1 - seg * (k + 0.5f), x, y1 - seg * (k + 1));
            c.drawPath(w, p);
        }
        c.restore();
        if (level < 0) return;   // Symbol ohne Stufenbalken
        p.setStyle(Paint.Style.FILL);
        float bw = s * 0.34f, gap = s * 0.12f, by = cy + s * 0.92f, bx = cx - (3 * bw + 2 * gap) / 2;
        for (int k = 0; k < 3; k++) { p.setColor(level > k ? RED : (dark ? 0x55FFFFFF : 0x33000000)); c.drawRoundRect(bx + k * (bw + gap), by, bx + k * (bw + gap) + bw, by + 4 * d, 2 * d, 2 * d, p); }
    }
    final class SeatButton extends View {
        int level; final boolean mirror; final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        SeatButton(Context c, boolean mirror) { super(c); this.mirror = mirror; setClickable(true); setLayerType(LAYER_TYPE_SOFTWARE, null); }
        @Override public void setPressed(boolean pr) { super.setPressed(pr); invalidate(); }
        @Override protected void onDraw(Canvas c) {
            float d = getResources().getDisplayMetrics().density, cx = getWidth() / 2f, cy = getHeight() / 2f, r = 40 * d;
            p.setStyle(Paint.Style.FILL);
            p.setColor(dark ? 0x66000000 : 0x30000000); p.setMaskFilter(new BlurMaskFilter(8 * d, BlurMaskFilter.Blur.NORMAL));
            c.drawCircle(cx, cy + 3 * d, r, p); p.setMaskFilter(null);
            p.setColor(isPressed() ? (dark ? 0xFF3A3A3E : 0xFFE4E4E6) : (dark ? 0xF02A2A2D : 0xF5FFFFFF)); c.drawCircle(cx, cy, r, p);
            if (level > 0) { p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2 * d); p.setColor(0x66E82127); c.drawCircle(cx, cy, r - 1 * d, p); }
            seatGlyph(c, p, cx + 4 * d, cy - 5 * d, 21 * d, level, mirror, d);
        }
    }
    interface SeatListener { void tap(int seat); }
    /** Vogelperspektive des Innenraums (Blender-Rendering) mit Sitzheizung auf allen fünf Sitzen. */
    final class TopView extends View {
        final int[] level = new int[5]; SeatListener listener; int pressed = -1;
        final Bitmap img = decode(dark ? R.drawable.top_dark : R.drawable.top_light);
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        float sc = 1, ox, oy;
        TopView(Context c) { super(c); setLayerType(LAYER_TYPE_SOFTWARE, null); }
        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            sc = Math.min(w / (float) img.getWidth(), h / (float) img.getHeight());
            ox = (w - img.getWidth() * sc) / 2; oy = (h - img.getHeight() * sc) / 2;
        }
        int hit(float x, float y) {
            for (int i = 0; i < 5; i++) { float sx = ox + TOP_SEATS[i][0] * sc, sy = oy + TOP_SEATS[i][1] * sc; if (Math.abs(x - sx) < 40 * sc && Math.abs(y - sy) < 60 * sc) return i; }
            return -1;
        }
        @Override public boolean onTouchEvent(MotionEvent e) {
            int h = hit(e.getX(), e.getY());
            switch (e.getAction()) {
                case MotionEvent.ACTION_DOWN: pressed = h; invalidate(); return h >= 0;
                case MotionEvent.ACTION_UP: if (pressed >= 0 && pressed == h && listener != null) listener.tap(h); pressed = -1; invalidate(); return true;
                case MotionEvent.ACTION_CANCEL: pressed = -1; invalidate(); return true;
            }
            return true;
        }
        @Override protected void onDraw(Canvas c) {
            float d = getResources().getDisplayMetrics().density;
            c.save(); c.translate(ox, oy); c.scale(sc, sc); c.drawBitmap(img, 0, 0, p); c.restore();
            for (int i = 0; i < 5; i++) {
                float x = ox + TOP_SEATS[i][0] * sc, y = oy + TOP_SEATS[i][1] * sc;
                int lvl = level[i];
                if (lvl > 0) {   // warmes Glühen auf dem Sitz
                    p.setStyle(Paint.Style.FILL);
                    p.setShader(new RadialGradient(x, y, 62 * sc, Color.argb(70 + 45 * lvl, 232, 33, 39), 0x00E82127, Shader.TileMode.CLAMP));
                    c.drawCircle(x, y, 62 * sc, p); p.setShader(null);
                }
                if (i == pressed) { p.setStyle(Paint.Style.FILL); p.setColor(0x33000000); c.drawCircle(x, y, 30 * d, p); }
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2.4f * d); p.setStrokeCap(Paint.Cap.ROUND);
                p.setColor(lvl > 0 ? RED : (i < 2 ? (dark ? 0x66FFFFFF : 0x55000000) : (dark ? 0xCCFFFFFF : 0xAA393C41)));
                waves(c, p, x, y - 8 * d, 24 * d);
                p.setStyle(Paint.Style.FILL);
                for (int k = 0; k < 3; k++) { p.setColor(lvl > k ? RED : (dark ? 0x55FFFFFF : 0x40000000)); c.drawRoundRect(x - 19 * d + k * 14 * d, y + 15 * d, x - 9 * d + k * 14 * d, y + 19 * d, 2 * d, 2 * d, p); }
            }
        }
    }
    final class Progress extends View {
        float frac = -1; final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Progress(Context c) { super(c); }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), hh = getHeight(), r = hh / 2;
            p.setColor(HAIR); c.drawRoundRect(0, 0, w, hh, r, r, p);
            if (frac >= 0) { p.setColor(TXT); c.drawRoundRect(0, 0, Math.max(hh, w * frac), hh, r, r, p); }
        }
    }
    final class VideoDrawable extends android.graphics.drawable.Drawable {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        @Override public void draw(Canvas c) {
            Rect b = getBounds(); float w = b.width(), hh = b.height(), cx = b.exactCenterX(), cy = b.exactCenterY();
            p.setShader(new LinearGradient(b.left, b.top, b.right, b.bottom, new int[]{0xFF1B2A4A, 0xFF3E6AE1, 0xFF7B4BD8}, new float[]{0, 0.55f, 1}, Shader.TileMode.CLAMP));
            c.drawRect(b, p); p.setShader(null);
            p.setColor(0x33000000); c.drawRect(b.left, b.top, b.right, b.top + hh * 0.11f, p); c.drawRect(b.left, b.bottom - hh * 0.11f, b.right, b.bottom, p);
            p.setColor(0x55FFFFFF);
            for (float x = b.left + w * 0.04f; x < b.right; x += w * 0.09f) {
                c.drawRoundRect(x, b.top + hh * 0.03f, x + w * 0.045f, b.top + hh * 0.08f, 3, 3, p);
                c.drawRoundRect(x, b.bottom - hh * 0.08f, x + w * 0.045f, b.bottom - hh * 0.03f, 3, 3, p);
            }
            p.setColor(0xFFFFFFFF); c.drawCircle(cx, cy, w * 0.15f, p);
            p.setColor(BLUE); Path t = new Path(); float s = w * 0.06f;
            t.moveTo(cx - s * 0.7f, cy - s); t.lineTo(cx + s * 1.1f, cy); t.lineTo(cx - s * 0.7f, cy + s); t.close(); c.drawPath(t, p);
        }
        @Override public void setAlpha(int a) { } @Override public void setColorFilter(ColorFilter cf) { }
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
    }
    final class NoteDrawable extends android.graphics.drawable.Drawable {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        @Override public void draw(Canvas c) {
            Rect b = getBounds(); float cx = b.exactCenterX(), cy = b.exactCenterY(), s = Math.min(b.width(), b.height()) * 0.15f;
            p.setColor(CARD2); c.drawRect(b, p); p.setColor(dark ? 0xFF55565A : 0xFFC4C7CB);
            c.drawCircle(cx - s * 0.5f, cy + s * 0.9f, s * 0.55f, p);
            p.setStrokeWidth(s * 0.18f); c.drawLine(cx, cy + s * 0.9f, cx, cy - s * 1.1f, p);
            c.drawRect(cx - s * 0.09f, cy - s * 1.2f, cx + s * 0.9f, cy - s * 0.85f, p);
        }
        @Override public void setAlpha(int a) { } @Override public void setColorFilter(ColorFilter cf) { }
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
    }

    /** Linien-Symbole im Tesla-Stil. */
    final class Glyph extends View {
        static final int POWER = 0, LEFT = 1, RIGHT = 2, PREV = 3, PLAY = 4, NEXT = 5, PLUS = 6, MINUS = 7, FAN = 8, SEAT = 9,
                MUSIC = 10, VIDEO = 11, GRID = 12, SUN = 13, MOON = 14, SPEAKER = 15, CLOSE = 16, SEARCH = 17;
        final int kind; final float size; final int color; boolean active; final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Glyph(Context c, int kind, float size, int color) { super(c); this.kind = kind; this.size = size; this.color = color; setClickable(true); }
        @Override public void setPressed(boolean pr) { super.setPressed(pr); invalidate(); }
        @Override protected void onDraw(Canvas c) {
            float d = getResources().getDisplayMetrics().density, w = getWidth(), hh = getHeight(), cx = w / 2, cy = hh / 2, s = size * d;
            boolean onDock = color == DOCK_ICON;
            if (isPressed()) { p.setStyle(Paint.Style.FILL); p.setColor(onDock || dark ? 0x30FFFFFF : 0x18000000); c.drawCircle(cx, cy, Math.min(Math.min(w, hh) * 0.46f, s * 2.8f), p); }
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2.2f * d); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND); p.setColor(color);
            Path pa = new Path();
            switch (kind) {
                case POWER:
                    p.setStyle(Paint.Style.FILL); p.setColor(active ? BLUE : (dark ? 0x40FFFFFF : 0xE6FFFFFF)); c.drawCircle(cx, cy, s * 1.85f, p);
                    p.setStyle(Paint.Style.STROKE); p.setColor(active ? 0xFFFFFFFF : ICON);
                    c.drawArc(new RectF(cx - s * 0.75f, cy - s * 0.62f, cx + s * 0.75f, cy + s * 0.88f), -55, 290, false, p);
                    c.drawLine(cx, cy - s * 0.9f, cx, cy + s * 0.05f, p); break;
                case LEFT: pa.moveTo(cx + s * 0.35f, cy - s * 0.8f); pa.lineTo(cx - s * 0.4f, cy); pa.lineTo(cx + s * 0.35f, cy + s * 0.8f); c.drawPath(pa, p); break;
                case RIGHT: pa.moveTo(cx - s * 0.35f, cy - s * 0.8f); pa.lineTo(cx + s * 0.4f, cy); pa.lineTo(cx - s * 0.35f, cy + s * 0.8f); c.drawPath(pa, p); break;
                case PLAY:
                    p.setStyle(Paint.Style.FILL); p.setColor(TXT); c.drawCircle(cx, cy, s * 1.6f, p); p.setColor(CARD);
                    if (active) { c.drawRoundRect(cx - s * 0.5f, cy - s * 0.6f, cx - s * 0.15f, cy + s * 0.6f, s * 0.08f, s * 0.08f, p); c.drawRoundRect(cx + s * 0.15f, cy - s * 0.6f, cx + s * 0.5f, cy + s * 0.6f, s * 0.08f, s * 0.08f, p); }
                    else { pa.moveTo(cx - s * 0.4f, cy - s * 0.65f); pa.lineTo(cx + s * 0.62f, cy); pa.lineTo(cx - s * 0.4f, cy + s * 0.65f); pa.close(); c.drawPath(pa, p); }
                    break;
                case PREV: case NEXT: {
                    float dir = kind == NEXT ? 1 : -1; p.setStyle(Paint.Style.FILL);
                    pa.moveTo(cx - dir * s * 0.6f, cy - s * 0.75f); pa.lineTo(cx + dir * s * 0.45f, cy); pa.lineTo(cx - dir * s * 0.6f, cy + s * 0.75f); pa.close(); c.drawPath(pa, p);
                    float bx = cx + dir * s * 0.55f; c.drawRoundRect(Math.min(bx, bx + dir * s * 0.2f), cy - s * 0.75f, Math.max(bx, bx + dir * s * 0.2f), cy + s * 0.75f, s * 0.05f, s * 0.05f, p); break; }
                case PLUS: c.drawLine(cx - s * 0.7f, cy, cx + s * 0.7f, cy, p); c.drawLine(cx, cy - s * 0.7f, cx, cy + s * 0.7f, p); break;
                case MINUS: c.drawLine(cx - s * 0.7f, cy, cx + s * 0.7f, cy, p); break;
                case SEARCH: c.drawCircle(cx - s * 0.15f, cy - s * 0.15f, s * 0.6f, p); c.drawLine(cx + s * 0.28f, cy + s * 0.28f, cx + s * 0.8f, cy + s * 0.8f, p); break;
                case CLOSE: c.drawLine(cx - s * 0.6f, cy - s * 0.6f, cx + s * 0.6f, cy + s * 0.6f, p); c.drawLine(cx + s * 0.6f, cy - s * 0.6f, cx - s * 0.6f, cy + s * 0.6f, p); break;
                case FAN:   // Lüfterrad mit vier Flügeln
                    for (int i = 0; i < 4; i++) {
                        c.save(); c.rotate(i * 90, cx, cy);
                        Path b = new Path(); b.moveTo(cx, cy); b.cubicTo(cx - s * 0.2f, cy - s * 0.5f, cx + s * 0.1f, cy - s * 1.0f, cx + s * 0.45f, cy - s * 0.8f);
                        b.cubicTo(cx + s * 0.6f, cy - s * 0.45f, cx + s * 0.35f, cy - s * 0.15f, cx, cy); c.drawPath(b, p); c.restore();
                    }
                    break;
                case SEAT: seatGlyph(c, p, cx - s * 0.25f, cy + s * 0.1f, s, -1, false, d, color); break;
                case MUSIC:
                    p.setStyle(Paint.Style.FILL); c.drawCircle(cx - s * 0.55f, cy + s * 0.6f, s * 0.32f, p); c.drawCircle(cx + s * 0.55f, cy + s * 0.4f, s * 0.32f, p);
                    p.setStyle(Paint.Style.STROKE);
                    c.drawLine(cx - s * 0.25f, cy + s * 0.6f, cx - s * 0.25f, cy - s * 0.8f, p); c.drawLine(cx + s * 0.85f, cy + s * 0.4f, cx + s * 0.85f, cy - s * 1.0f, p);
                    c.drawLine(cx - s * 0.25f, cy - s * 0.8f, cx + s * 0.85f, cy - s * 1.0f, p); break;
                case VIDEO:
                    c.drawRoundRect(cx - s * 1.0f, cy - s * 0.75f, cx + s * 1.0f, cy + s * 0.75f, s * 0.15f, s * 0.15f, p);
                    p.setStyle(Paint.Style.FILL); pa.moveTo(cx - s * 0.3f, cy - s * 0.38f); pa.lineTo(cx + s * 0.42f, cy); pa.lineTo(cx - s * 0.3f, cy + s * 0.38f); pa.close(); c.drawPath(pa, p); break;
                case GRID:
                    p.setStyle(Paint.Style.FILL);
                    for (int i = 0; i < 2; i++) for (int j = 0; j < 2; j++) c.drawRoundRect(cx - s * 0.9f + i * s * 1.0f, cy - s * 0.9f + j * s * 1.0f, cx - s * 0.1f + i * s * 1.0f, cy - s * 0.1f + j * s * 1.0f, s * 0.15f, s * 0.15f, p);
                    break;
                case SUN:
                    c.drawCircle(cx, cy, s * 0.45f, p);
                    for (int k = 0; k < 8; k++) { double a = Math.PI / 4 * k; c.drawLine(cx + (float) Math.cos(a) * s * 0.8f, cy + (float) Math.sin(a) * s * 0.8f, cx + (float) Math.cos(a) * s * 1.15f, cy + (float) Math.sin(a) * s * 1.15f, p); }
                    break;
                case MOON: { p.setStyle(Paint.Style.FILL); Path mo = new Path(); mo.addCircle(cx, cy, s * 0.9f, Path.Direction.CW);
                    Path cut = new Path(); cut.addCircle(cx + s * 0.5f, cy - s * 0.35f, s * 0.75f, Path.Direction.CW); mo.op(cut, Path.Op.DIFFERENCE); c.drawPath(mo, p); break; }
                case SPEAKER: {
                    p.setStyle(Paint.Style.FILL); float x0 = cx - s * 0.9f;
                    pa.moveTo(x0, cy - s * 0.32f); pa.lineTo(x0 + s * 0.35f, cy - s * 0.32f); pa.lineTo(x0 + s * 0.85f, cy - s * 0.78f);
                    pa.lineTo(x0 + s * 0.85f, cy + s * 0.78f); pa.lineTo(x0 + s * 0.35f, cy + s * 0.32f); pa.lineTo(x0, cy + s * 0.32f); pa.close(); c.drawPath(pa, p);
                    p.setStyle(Paint.Style.STROKE);
                    c.drawArc(new RectF(cx - s * 0.35f, cy - s * 0.45f, cx + s * 0.45f, cy + s * 0.45f), -50, 100, false, p);
                    c.drawArc(new RectF(cx - s * 0.55f, cy - s * 0.85f, cx + s * 0.85f, cy + s * 0.85f), -50, 100, false, p); break; }
            }
        }
    }
}
