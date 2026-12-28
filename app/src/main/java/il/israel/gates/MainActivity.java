package il.israel.gates;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * המסך הראשי: דף השערים מהשרת (מפה חיה, שערים, הגדרות אישיות, כניסה עם גוגל) בתוך WebView.
 * בפעם הראשונה – מדביקים את הקישור האישי (או פותחים אותו מוואטסאפ ובוחרים "שערים").
 */
public class MainActivity extends Activity {
    private WebView web;
    private android.webkit.PermissionRequest micReq;
    private long unlockedAt = 0;
    private boolean authing = false;
    private GeolocationPermissions.Callback geoCb; // מחכים לתשובת המשתמש להרשאת המיקום (18/11)
    private String geoOrigin;
    private android.webkit.ValueCallback<Uri[]> fileCb; // 📎 בחירת קבצים מהדף (24/11)
    private Uri camUri;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.theme(this);
        LocalEngine.init(this);
        Brand.apply(this); // 21/11: "העוזר שלי" למנהל
        if (Prefs.carScreen(this)) { Net.start(this); ClipAgent.start(this); } // 📶 סים של הרכב כשאין אינטרנט ברשת הרגילה // 🎥 22/11: גם בפתיחת האפליקציה ברכב, לא רק כשמשדרים מיקום
        { final android.content.Context x = getApplicationContext(); new Thread(() -> { WorkoutService.sendPending(x); MeetingRecService.sendPending(x); }).start(); } // 🏃 אימונים / 🎙️ הקלטות פגישה שלא נשלחו
        // 🔐 26/11: התקנה חדשה אחרי מעבר לחתימה חדשה – ההגדרות מהאפליקציה הקודמת (ברכב: מהתסריט; בטלפון: מלוח ההעתקה)
        Updater.NEW = Migrate.onNewKey(this);
        if (!Migrate.importIfFresh(this, getIntent().getStringExtra("restore"))) Migrate.importFromClipboard(this);
        take(getIntent());
        show();
        quickMtg(getIntent()); // 📲 18/12: כפתור מהיר "הקלטת פגישה" – ההקלטה מתחילה מיד
        openHash(getIntent()); // 🔔 14/12: לחיצה על התראה / קישור עם ‎#round – ישר לשולחן העגול
        NoteJob.schedule(this);
        if (doUpdate(getIntent())) return;
        Updater.check(this, true); // פעם ביום: חלון רק אם יש גרסה חדשה
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        String un = i.getStringExtra("unlockUrl"); // 🔐 23/11: אחרי תבנית במסך הרכב – הדף שביקשו (הדשבורד)
        if (un != null && web != null && un.startsWith("https://")) { web.loadUrl(un); return; }
        String once = i.getStringExtra("loadOnce"); // 📸 22/11: אחרי צילום מסך – עורך + שאלה מה לעשות
        if (once != null && web != null && Prefs.valid(Prefs.url(this)) && once.startsWith("https://")) { web.loadUrl(once); return; }
        if (doUpdate(i)) return;
        if (take(i)) show();
        quickMtg(i);
        openHash(i);
    }

    /** 🆕 15/12: לחיצה על ההתראה "יש עדכון" – הורדה והתקנה מיד */
    private boolean doUpdate(Intent i) {
        if (i == null || !i.getBooleanExtra("doUpdate", false)) return false;
        i.removeExtra("doUpdate");
        Updater.install(this);
        return true;
    }

    /** 📲 18/12: הכפתור במרכז הבקרה / הווידג'ט כשנבחרה "הקלטת פגישה" – מתחילים מיד (בלי הרשאת מיקרופון – מבקשים, ואז מתחילים) */
    private void quickMtg(Intent i) {
        if (i == null || !i.getBooleanExtra("mtgStart", false)) return;
        i.removeExtra("mtgStart");
        String r = MeetingRecService.begin(this);
        if ("perm".equals(r)) requestPermissions(new String[] { Manifest.permission.RECORD_AUDIO }, 79);
        else Toast.makeText(this, "ok".equals(r) ? "🎙️ ההקלטה התחילה" : r, Toast.LENGTH_LONG).show();
    }

    /** 🔔 14/12: התראה מהעוזר ("openHash") או קישור לדשבורד עם ‎#round (נשמר בלי ה-#) – פותחים את הדשבורד באותו מקום. */
    private String pendingHash = null;
    private boolean clearHistNext = false; private long backAt = 0;
    private void openHash(Intent i) {
        String h = i == null ? null : i.getStringExtra("openHash");
        if (h == null) { h = pendingHash; }
        pendingHash = null;
        if (i != null) i.removeExtra("openHash");
        if (h == null || !h.matches("[a-z]{2,12}(/[0-9]{1,9})?|go-[a-z]{2,8}") || web == null || !Prefs.isDash(Prefs.admin(this))) return;
        // 🧭 21/12: הדשבורד כבר פתוח → עוברים למסך בתוך הדף (בלי טעינה מחדש, כך שחזור מוביל לבית ולא לעותק הקודם של הדף)
        final String base = Prefs.admin(this).split("#")[0], hh = h, cur = web.getUrl();
        if (cur != null && samePage(cur, base)) {
            web.evaluateJavascript("(window.navGo&&navGo('" + hh + "',1))?1:(/^go-/.test('" + hh + "')&&window.goDeep?(goDeep('" + hh.replace("go-", "") + "'),1):0)", r -> { if (!"1".equals(r)) { clearHistNext = true; web.loadUrl(base + "#" + hh); } });
            return;
        }
        clearHistNext = true; web.loadUrl(base + "#" + h);
    }

    /** קישור שנפתח מבחוץ: קישור אורח (מלא או קצר) → נשמר; כל קישור אחר של השרת → לדפדפן. */
    private boolean take(Intent i) {
        Uri d = i == null ? null : i.getData();
        if (d == null) return false;
        if (Prefs.valid(d.toString())) { Prefs.setUrl(this, d.toString()); return true; }
        if (Prefs.isDash(d.toString())) { String fr = d.getFragment(); if (fr != null && fr.matches("[a-z]{2,12}")) pendingHash = fr; d = d.buildUpon().fragment(null).build(); Prefs.setAdmin(this, d.toString()); Prefs.setAdminView(this, true); Toast.makeText(this, "🛡️ מצב מנהל הופעל", Toast.LENGTH_SHORT).show(); return true; }
        if (Prefs.isShort(d.toString())) { useLink(d.toString()); return false; }
        if ("/pair".equals(d.getPath()) && d.getQueryParameter("c") != null) { approvePair(d.getQueryParameter("c")); return false; } // 🚗 ברקוד ממסך הרכב
        try { startActivity(new Intent(Intent.ACTION_VIEW, d).addCategory(Intent.CATEGORY_BROWSABLE).setPackage("com.android.chrome")); }
        catch (Exception e) { Toast.makeText(this, "זה לא קישור של שערים. פתח אותו בדפדפן.", Toast.LENGTH_LONG).show(); }
        return false;
    }

    /** קישור מלא או קצר (מוואטסאפ / הדבקה): קצר → פונים לשרת ומקבלים את המלא. */
    private void useLink(String u) {
        if (Prefs.valid(u)) { Prefs.setUrl(this, u); show(); return; }
        if (Prefs.isDash(u)) { Prefs.setAdmin(this, u); Prefs.setAdminView(this, true); show(); return; }
        if (!Prefs.isShort(u)) { Toast.makeText(this, "זה לא קישור תקין. העתק את כל הקישור שקיבלת.", Toast.LENGTH_LONG).show(); return; }
        Toast.makeText(this, "בודק את הקישור…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String full = Prefs.resolveShort(u);
            runOnUiThread(() -> {
                if (full == null) { Toast.makeText(this, "הקישור פג או לא תקין. בקש קישור חדש.", Toast.LENGTH_LONG).show(); return; }
                Prefs.setUrl(this, full);
                show();
            });
        }).start();
    }

    /** מה פותחים: הדשבורד (מצב מנהל) או דף השערים האישי */
    private String startUrl() {
        boolean g = Prefs.valid(Prefs.url(this)), a = Prefs.isDash(Prefs.admin(this));
        if (a && (Prefs.adminView(this) || !g || !Prefs.carScreen(this))) return Prefs.admin(this); // 🏠 25/11 (הבעלים, סרטון: "נפתח על השערים וקופץ"): בטלפון – תמיד ישר לדשבורד; ברכב – לפי הבחירה (שערים)
        return g ? Prefs.url(this) : null;
    }

    /** 📱 30/11: כניסה / החלפת משתמש עם מספר טלפון + קוד בוואטסאפ (מההגדרות) */
    static boolean wantJoin = false;
    /** 🔒 30/11: התנתקות / החלפת משתמש – בלי מצב מנהל, בלי עוגיות (כניסה לדשבורד), בלי נתונים שמורים של דפים */
    static void wipeAdmin(android.content.Context c) {
        Prefs.setAdmin(c, "");
        try { android.webkit.CookieManager cm = android.webkit.CookieManager.getInstance(); cm.removeAllCookies(null); cm.flush(); } catch (Exception e) { /* אין */ }
        try { android.webkit.WebStorage.getInstance().deleteAllData(); } catch (Exception e) { /* אין */ }
        try { for (java.io.File f : c.getFilesDir().listFiles()) if (f.getName().startsWith("shell-") || f.getName().startsWith("page-") || f.getName().startsWith("good-")) f.delete(); } catch (Exception e) { /* אין */ } // עותקי הדפים השמורים
        try { android.webkit.WebView w = new android.webkit.WebView(c); w.clearCache(true); w.destroy(); } catch (Exception e) { /* אין */ }
    }
    static final String JOIN = "https://isrnb.duckdns.org/join";
    private void show() {
        if (wantJoin) { wantJoin = false; openWeb(JOIN); return; }
        if (startUrl() == null) { onboarding(); return; }
        if (Prefs.valid(Prefs.url(this)) && getSharedPreferences("gates", MODE_PRIVATE).getBoolean("firstSettings", true)) {
            getSharedPreferences("gates", MODE_PRIVATE).edit().putBoolean("firstSettings", false).apply();
            startActivity(new Intent(this, SettingsActivity.class));
        }
        openWeb();
        CarSafe.restore(this);
        CarSafe.ensureKey(this, () -> { if (web != null && CarLock.isGatesPage(this, web.getUrl())) web.post(this::openWeb); }); // 🔑 26/12
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private void onboarding() { if (Prefs.isCarUnit() && !manualLogin) pairScreen(); else onboardingManual(); }
    private boolean manualLogin = false;

    // ---------- 🚗 כניסה במסך הרכב: ברקוד שסורקים עם הטלפון (19/11) ----------
    private String pairId, pairSecret;

    private void pairScreen() {
        getWindow().setStatusBarColor(Color.parseColor("#1E3A8A"));
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.setBackgroundColor(Ui.BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        sv.addView(root);
        root.addView(Ui.hero(this, "🚗 חיבור מסך הרכב", "סורקים את הברקוד עם הטלפון – וזהו"));
        LinearLayout k = Ui.card(this, root, "📷 סרוק עם הטלפון");
        android.widget.ImageView img = new android.widget.ImageView(this);
        img.setAdjustViewBounds(true);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(300), dp(300));
        ip.gravity = android.view.Gravity.CENTER_HORIZONTAL;
        k.addView(img, ip);
        TextView st = new TextView(this);
        st.setTextSize(17); st.setTextColor(Ui.INK); st.setGravity(android.view.Gravity.CENTER); st.setPadding(0, dp(10), 0, dp(6));
        k.addView(st);
        Ui.step(this, k, 1, false, "בטלפון: אפליקציית השערים ← ⚙️ הגדרות ← \"חיבור מסך רכב\"", "\"סרוק את הברקוד\" או \"הקלד את הקוד\". אפשר גם עם המצלמה הרגילה", null, null);
        Ui.step(this, k, 2, false, "לוחצים \"חבר\" בטלפון", "הרכב מתחבר לבד תוך כמה שניות", null, null);
        Ui.button(this, k, "🔄 ברקוד חדש", false, v -> newPair(img, st));
        LinearLayout k2 = Ui.card(this, root, "כניסה אחרת");
        Ui.button(this, k2, "📱 עם מספר טלפון או קישור", false, v -> { manualLogin = true; pairId = null; onboardingManual(); });
        setContentView(sv);
        newPair(img, st);
    }

    private void newPair(android.widget.ImageView img, TextView st) {
        st.setText("⏳ יוצר ברקוד…");
        pairId = null;
        new Thread(() -> {
            String r = http("https://isrnb.duckdns.org/pair?step=new", "");
            runOnUiThread(() -> {
                try {
                    org.json.JSONObject j = new org.json.JSONObject(r);
                    if (!j.optBoolean("ok")) { st.setText("⚠️ " + j.optString("r", "נסה שוב")); return; }
                    org.json.JSONArray q = j.getJSONArray("qr");
                    int n = q.length(), pad = 4, sz = n + pad * 2;
                    android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(sz, sz, android.graphics.Bitmap.Config.ARGB_8888);
                    bm.eraseColor(Color.WHITE);
                    for (int y = 0; y < n; y++) { String row = q.getString(y); for (int x = 0; x < n; x++) if (row.charAt(x) == '1') bm.setPixel(x + pad, y + pad, Color.BLACK); }
                    android.graphics.Bitmap big = android.graphics.Bitmap.createScaledBitmap(bm, sz * 10, sz * 10, false);
                    img.setImageBitmap(big);
                    pairId = j.getString("id"); pairSecret = j.getString("secret");
                    String cd = j.optString("code", "");
                    st.setText((cd.length() == 6 ? "או הקלד בטלפון את הקוד:  " + cd.substring(0, 3) + " " + cd.substring(3) + "\n" : "") + "מחכה… (תקף ל-5 דקות)");
                    pollPair(pairId, img, st);
                } catch (Exception e) { st.setText("⚠️ אין חיבור לאינטרנט. לחץ \"ברקוד חדש\""); }
            });
        }).start();
    }

    private void pollPair(String id, android.widget.ImageView img, TextView st) {
        new android.os.Handler(getMainLooper()).postDelayed(() -> {
            if (!id.equals(pairId)) return; // ברקוד חדש / יצאנו מהמסך
            new Thread(() -> {
                String r = http("https://isrnb.duckdns.org/pair?step=poll", "id=" + id + "&s=" + pairSecret);
                runOnUiThread(() -> {
                    if (!id.equals(pairId)) return;
                    try {
                        org.json.JSONObject j = new org.json.JSONObject(r);
                        String s = j.optString("state");
                        if ("ok".equals(s) && Prefs.valid(j.optString("link"))) {
                            pairId = null;
                            CarSafe.paired(this, j.getString("link")); // 26/12: המפתח של הרכב; ההגדרות חוזרות מהשרת ב-show
                            Toast.makeText(this, "✅ מסך הרכב מחובר", Toast.LENGTH_LONG).show();
                            show();
                            CarCheck.run(this, "אחרי חיבור בברקוד");
                            return;
                        }
                        if ("expired".equals(s)) { st.setText("⌛ הברקוד פג. לחץ \"ברקוד חדש\""); img.setAlpha(0.25f); pairId = null; return; }
                    } catch (Exception e) { /* תקלה רגעית – ממשיכים */ }
                    pollPair(id, img, st);
                });
            }).start();
        }, 2000);
    }

    /** בטלפון: נסרק ברקוד ממסך הרכב (מצלמה רגילה) → אישור */
    private void approvePair(String c) { Pair.approve(this, c, false); }

    static String http(String url, String body) {
        try {
            java.net.HttpURLConnection h = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            h.setRequestMethod("POST"); h.setDoOutput(true); h.setConnectTimeout(12000); h.setReadTimeout(15000);
            h.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            byte[] b = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            try (java.io.OutputStream o = h.getOutputStream()) { o.write(b); }
            java.io.InputStream is = h.getResponseCode() < 400 ? h.getInputStream() : h.getErrorStream();
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream(); byte[] buf = new byte[4096]; int n;
            while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toString("UTF-8");
        } catch (Exception e) { return ""; }
    }

    private void onboardingManual() {
        getWindow().setStatusBarColor(Color.parseColor("#1E3A8A"));
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.setBackgroundColor(Ui.BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        sv.addView(root);
        root.addView(Ui.hero(this, "🚪 שערים", "השערים נפתחים לבד כשמתקרבים"));
        LinearLayout k0 = Ui.card(this, root, "📱 כניסה עם מספר טלפון");
        Ui.note(this, k0, "מקלידים את מספר הטלפון, מקבלים קוד בוואטסאפ ונכנסים. פעם אחת בלבד – המכשיר נשאר מחובר.");
        Ui.button(this, k0, "📱 כניסה עם מספר טלפון", true, v -> openWeb("https://isrnb.duckdns.org/join"));
        LinearLayout k = Ui.card(this, root, "יש לך קישור ישן?");
        Ui.note(this, k, "עדיף להיכנס עם מספר הטלפון. קישור אישי שקיבלת בעבר עדיין עובד בינתיים.");
        Ui.step(this, k, 1, false, "לוחצים על הקישור בוואטסאפ", "ובוחרים לפתוח עם \"שערים\"", null, null);
        Ui.step(this, k, 2, false, "או מדביקים אותו כאן", null, null, null);
        EditText e = new EditText(this);
        e.setHint("https://isrnb.duckdns.org/g/…");
        e.setSingleLine(true);
        e.setTextSize(15);
        e.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12));
        e.setBackground(Ui.round(Ui.SOFT, Ui.dp(this, 12)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, Ui.dp(this, 8), 0, Ui.dp(this, 4));
        k.addView(e, lp);
        Ui.button(this, k, "📋 הדבק מהלוח", false, v -> {
            android.content.ClipboardManager cm = getSystemService(android.content.ClipboardManager.class);
            if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) e.setText(String.valueOf(cm.getPrimaryClip().getItemAt(0).coerceToText(this)).trim());
        });
        Ui.button(this, k, "המשך", true, v -> {
            useLink(e.getText().toString().trim());
        });
        setContentView(sv);
    }

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void showOffline() {
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.setBackgroundColor(Ui.BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        sv.addView(root);
        root.addView(Ui.hero(this, "🚪 שערים", "אין חיבור לאינטרנט"));
        LinearLayout k = Ui.card(this, root, "⚠️ אין חיבור");
        Ui.note(this, k, "הדף לא נטען. בדוק קליטה או אינטרנט ונסה שוב. אם הרכב מחובר, השידור ברקע ממשיך לנסות לבד.");
        Ui.button(this, k, "🔄 נסה שוב", true, v -> openWeb());
        Ui.button(this, k, "⚙️ הגדרות: רכבים והרשאות", false, v -> startActivity(new Intent(this, SettingsActivity.class)));
        setContentView(sv);
    }

    private void openWeb() { openWeb(startUrl()); }
    private void askUnlock(String url) { LocalEngine.log("🔐 מעבר לדשבורד נחסם – הרכב נעול, פותח מסך תבנית"); try { startActivity(new Intent(this, PatternActivity.class).putExtra("url", url)); } catch (Exception e) { LocalEngine.log("🔐 מסך התבנית לא נפתח: " + e.getClass().getSimpleName()); } }
    // 📵 23/11: עותק של הדף בקובץ של האפליקציה – נשמר אחרי כל טעינה מוצלחת (פעם בשעה לכל כתובת), ונפתח כשאין אינטרנט
    private volatile boolean savedShown = false;
    private final java.util.Map<String, Long> savedAt = new java.util.HashMap<>();
    private java.io.File pageFile(String url) {
        try { byte[] h = java.security.MessageDigest.getInstance("SHA-1").digest(url.getBytes(java.nio.charset.StandardCharsets.UTF_8)); StringBuilder b = new StringBuilder(); for (int i = 0; i < 8; i++) b.append(String.format("%02x", h[i])); return new java.io.File(getFilesDir(), "page-" + b + ".html"); } catch (Exception e) { return null; }
    }
    private String savedPage(String url) {
        try { java.io.File f = pageFile(url); return f != null && f.exists() ? new String(java.nio.file.Files.readAllBytes(f.toPath()), java.nio.charset.StandardCharsets.UTF_8) : null; } catch (Exception e) { return null; }
    }
    private void savePage(final String url) {
        try {
            Uri u = Uri.parse(url);
            if (url == null || !url.startsWith("https://") || siteHost == null || !siteHost.equals(u.getHost()) || !u.getPath().startsWith("/gate/")) return;
            Long last = savedAt.get(url); if (last != null && System.currentTimeMillis() - last < 3600000) return;
            savedAt.put(url, System.currentTimeMillis());
            final String cookie = android.webkit.CookieManager.getInstance().getCookie(url), ua = web.getSettings().getUserAgentString();
            new Thread(() -> {
                try {
                    java.net.HttpURLConnection h = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
                    h.setConnectTimeout(8000); h.setReadTimeout(10000); h.setInstanceFollowRedirects(false); h.setRequestProperty("User-Agent", ua);
                    if (cookie != null) h.setRequestProperty("Cookie", cookie);
                    if (h.getResponseCode() != 200 || String.valueOf(h.getContentType()).indexOf("text/html") < 0) { h.disconnect(); return; }
                    byte[] body; try (java.io.InputStream in = h.getInputStream()) { body = readAll(in); } h.disconnect();
                    String html = new String(body, java.nio.charset.StandardCharsets.UTF_8);
                    if (!html.contains("GatesApp") || body.length > 3000000) return; // רק הדף האמיתי (לא דף כניסה / שגיאה)
                    java.io.File f = pageFile(url), tmp = new java.io.File(getFilesDir(), "page.tmp"); if (f == null) return;
                    java.nio.file.Files.write(tmp.toPath(), body); tmp.renameTo(f);
                } catch (Exception e) { /* בלי רשת – נשאר העותק הקודם */ }
            }).start();
        } catch (Exception e) { /* בלי */ }
    }
    // ⚡ 25/11: מבנה הדפים (דשבורד, שערים, לשוניות) נפתח מעותק בתוך האפליקציה – מיד, בלי לחכות לשרת; ברקע נבדקת גרסה חדשה לפתיחה הבאה. הנתונים תמיד מהשרת
    private volatile String uaStr = null;
    private final java.util.Map<String, Long> shellAt = new java.util.concurrent.ConcurrentHashMap<>();
    private java.io.File shellFile(String url) { java.io.File f = pageFile(url); return f == null ? null : new java.io.File(getFilesDir(), "shell-" + f.getName()); }
    private boolean shellUrl(Uri u) {
        String q = u.getQuery() == null ? "" : "&" + u.getQuery();
        return "https".equals(u.getScheme()) && siteHost != null && siteHost.equals(u.getHost()) && u.getPath() != null && u.getPath().startsWith("/gate/")
            && !q.matches(".*&(pdf|snap|sw|xc|ec|byd|pair|join)=.*") && !q.matches(".*&a=(grantget|clipv|clipget|sw)(&.*)?$");
    }
    private android.webkit.WebResourceResponse fastPage(WebResourceRequest r) {
        try {
            if (!"GET".equals(r.getMethod()) || !online()) return null; // בלי רשת – הטיפול הקיים (העותק השמור / מסך "אין חיבור")
            java.util.Map<String, String> hd = r.getRequestHeaders(); String acc = hd == null ? null : hd.get("Accept");
            if (acc == null || acc.indexOf("text/html") < 0 || hd.containsKey("Range") || !shellUrl(r.getUrl())) return null;
            String url = r.getUrl().toString(); java.io.File f = shellFile(url);
            if (useGood.remove(url) != null) { java.io.File g = goodFile(url); if (g != null && g.exists()) { goodNow.add(url); java.util.Map<String, String> gh = new java.util.HashMap<>(); gh.put("Cache-Control", "no-store"); return new android.webkit.WebResourceResponse("text/html", "utf-8", 200, "OK", gh, new java.io.FileInputStream(g)); } } // 🩹 1/12: העותק האחרון שעבד
            refreshShell(url, r.isForMainFrame() ? 0 : 60000);
            if (f == null || !f.exists()) return null; // פעם ראשונה – מהשרת כרגיל (והעותק נשמר ברקע)
            java.util.Map<String, String> rh = new java.util.HashMap<>(); rh.put("Cache-Control", "no-store");
            return new android.webkit.WebResourceResponse("text/html", "utf-8", 200, "OK", rh, new java.io.FileInputStream(f));
        } catch (Exception e) { return null; }
    }
    private void refreshShell(final String url, long minGap) {
        Long last = shellAt.get(url); if (last != null && System.currentTimeMillis() - last < Math.max(minGap, 5000)) return;
        shellAt.put(url, System.currentTimeMillis());
        final String cookie = android.webkit.CookieManager.getInstance().getCookie(url), ua = uaStr;
        new Thread(() -> {
            try {
                java.io.File f = shellFile(url); if (f == null) return;
                java.net.HttpURLConnection h = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
                h.setConnectTimeout(8000); h.setReadTimeout(15000); h.setInstanceFollowRedirects(false); if (ua != null) h.setRequestProperty("User-Agent", ua);
                h.setRequestProperty("Accept", "text/html");
                if (cookie != null) h.setRequestProperty("Cookie", cookie);
                int code = h.getResponseCode();
                if (code == 200 && "1".equals(h.getHeaderField("X-GA-Shell"))) {
                    byte[] body; try (java.io.InputStream in = h.getInputStream()) { body = readAll(in); } h.disconnect();
                    if (body.length > 3000000) return;
                    java.io.File tmp = new java.io.File(getFilesDir(), "shell-" + Thread.currentThread().getId() + ".tmp");
                    java.nio.file.Files.write(tmp.toPath(), body); tmp.renameTo(f);
                } else { h.disconnect(); if (code != 304 && code < 500) f.delete(); } // יציאה / כניסה פגה / דף שאינו מבנה – לא שומרים עותק
            } catch (Exception e) { /* בלי רשת – נשאר העותק הקודם */ }
        }).start();
    }
    private static byte[] readAll(java.io.InputStream in) throws java.io.IOException { java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream(); byte[] b = new byte[16384]; int n; while ((n = in.read(b)) > 0) o.write(b, 0, n); return o.toByteArray(); }
    private volatile boolean offlineShown = false, netWatched = false;
    private boolean online() { try { android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE); android.net.NetworkInfo ni = cm.getActiveNetworkInfo(); return ni != null && ni.isConnected(); } catch (Exception e) { return true; } }
    // כשהתקשורת חוזרת: חזרה לטעינה רגילה; ממסך "אין חיבור" – פותחים שוב את הדף. הדף עצמו ממשיך לבד (ופתיחה שבתור נשלחת)
    private void watchNet() {
        if (netWatched || android.os.Build.VERSION.SDK_INT < 24) return; netWatched = true;
        try { ((android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE)).registerDefaultNetworkCallback(new android.net.ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(android.net.Network n) { runOnUiThread(() -> { if (web != null) web.getSettings().setCacheMode(WebSettings.LOAD_DEFAULT); if (offlineShown || savedShown) { offlineShown = false; savedShown = false; openWeb(); } }); }
        }); } catch (Exception e) { /* בלי */ }
    }

    private void openWeb(String start) {
        savedShown = false;
        if (CarLock.needed(this) && !CarLock.isGatesPage(this, start) && Prefs.valid(Prefs.url(this))) start = Prefs.url(this); // 🔐 מסך הרכב נעול: מתחילים בדף השערים
        web = new WebView(this);
        web.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setGeolocationEnabled(true);
        ws.setCacheMode(online() ? WebSettings.LOAD_DEFAULT : WebSettings.LOAD_CACHE_ELSE_NETWORK); // 📵 22/11: בלי תקשורת – העותק השמור של הדף
        watchNet();
        ws.setUserAgentString(ws.getUserAgentString() + (Prefs.carScreen(this) ? " GatesCar/1" : "") + " GatesApp/1"); // הדף מזהה שזו האפליקציה (מסתיר שידור מהדפדפן, מציג "הגדרות")
        uaStr = ws.getUserAgentString();
        web.addJavascriptInterface(new Bridge(), "GatesApp");
        final String host = Uri.parse(start).getHost(); siteHost = host;
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onReceivedError(WebView v, WebResourceRequest r, android.webkit.WebResourceError e) {
                if (r.isForMainFrame() && !savedShown) { String u0 = r.getUrl().toString(), html = savedPage(u0); if (html != null) { savedShown = true; v.loadDataWithBaseURL(u0, html, "text/html", "utf-8", u0); return; } } // 📵 23/11: העותק שהאפליקציה שמרה בעצמה (מסך הרכב לא שמר עותק בדפדפן)
                if (r.isForMainFrame()) { WebSettings s2 = v.getSettings(); if (s2.getCacheMode() != WebSettings.LOAD_CACHE_ONLY) { s2.setCacheMode(WebSettings.LOAD_CACHE_ONLY); v.reload(); return; } offlineShown = true; showOffline(); } // קודם העותק השמור, ורק אם אין – מסך "אין חיבור" // בלי קליטה: מסך בעברית, בלי להציג את הקישור הסודי (18/11)
            }
            @Override
            public android.webkit.WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) { return fastPage(r); } // ⚡ 25/11
            @Override
            public void onPageFinished(WebView v, String url) { if (clearHistNext) { clearHistNext = false; v.clearHistory(); } if (!savedShown) savePage(url); if (slideDir != 0) slideEnd(); checkStuck(url); }
            @Override
            public void onPageCommitVisible(WebView v, String url) { if (slideDir != 0) v.postDelayed(MainActivity.this::slideEnd, 60); } // 🎞️ הדף החדש מוכן לתצוגה
            @Override
            public void onPageStarted(WebView v, String url, android.graphics.Bitmap f) {
                if (url != null && url.startsWith("https://") && host != null && host.equals(Uri.parse(url).getHost()) && CarLock.needed(MainActivity.this) && !CarLock.isGatesPage(MainActivity.this, url)) { v.stopLoading(); askUnlock(url); v.loadUrl(Prefs.url(MainActivity.this)); return; } /* 🔐 23/11 */ try { pageHost = Uri.parse(url).getHost(); } catch (Exception e) { pageHost = ""; } }
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                // באפליקציה נשארים רק דפי השערים; כניסה עם גוגל (גוגל חוסמת בתוך אפליקציות), וואטסאפ, OwnTracks וכו' – בחוץ
                boolean inside = "https".equals(u.getScheme()) && host != null && host.equals(u.getHost()) && !u.getPath().endsWith("/google");
                if (inside && CarLock.needed(MainActivity.this) && !CarLock.isGatesPage(MainActivity.this, u.toString())) { askUnlock(u.toString()); return true; } // 🔐 23/11: מסך הרכב – רק דף השערים בלי תבנית
                if (inside && Prefs.carScreen(MainActivity.this) && !CarLock.isGatesPage(MainActivity.this, u.toString())) LocalEngine.log("🧭 מעבר לדף: " + (u.getFragment() != null ? "#" + u.getFragment() : "") + " (נעול: " + (CarLock.needed(MainActivity.this) ? "כן" : "לא") + ")");
                if (inside) { String cur = v.getUrl(); if (r.isForMainFrame() && cur != null && !samePage(cur, u.toString()) && slideDir == 0) slideStart(CarLock.isGatesPage(MainActivity.this, u.toString()) ? -1 : 1); return false; } // 🎞️ 25/11
                if ("mail.google.com".equals(u.getHost())) { // 📧 מייל: אפליקציית Gmail (המייל עצמו, ואם לא – פתיחת Gmail), אחרת הדפדפן (18/11)
                    try { startActivity(new Intent(Intent.ACTION_VIEW, u).setPackage("com.google.android.gm")); return true; } catch (Exception e) { /* Gmail לא מקבל את הקישור */ }
                    Intent g = getPackageManager().getLaunchIntentForPackage("com.google.android.gm");
                    if (g != null) { startActivity(g); return true; }
                }
                if ("intent".equals(u.getScheme())) { // קישור לאפליקציה (Gmail / וואטסאפ): פותחים אותה; אין – הקישור הרגיל (18/11)
                    String fb = null;
                    try {
                        Intent in = Intent.parseUri(u.toString(), Intent.URI_INTENT_SCHEME);
                        fb = in.getStringExtra("browser_fallback_url");
                        if ("com.google.android.gm".equals(in.getPackage()) && fb != null) in = new Intent(Intent.ACTION_VIEW, Uri.parse(fb)).setPackage("com.google.android.gm"); // Gmail: הקישור המלא – פותח את המייל עצמו
                        in.addCategory(Intent.CATEGORY_BROWSABLE); in.setComponent(null); in.setSelector(null);
                        startActivity(in); return true;
                    } catch (Exception e) {
                        if (fb != null) try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(fb))); return true; } catch (Exception e2) { /* אין */ }
                    }
                    Toast.makeText(MainActivity.this, "אין אפליקציה שפותחת את זה", Toast.LENGTH_SHORT).show();
                    return true;
                }
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception e) { Toast.makeText(MainActivity.this, "אין אפליקציה שפותחת את זה", Toast.LENGTH_SHORT).show(); }
                return true;
            }
        });
        web.setDownloadListener((url, ua, cd, mime, len) -> { // 📥 26/11: הורדה מקישור באתר
            try {
                if (url.startsWith("blob:") || url.startsWith("data:")) return; // קבצים שהדף יצר – דרך GatesApp.saveFile
                android.app.DownloadManager.Request r = new android.app.DownloadManager.Request(Uri.parse(url));
                String ck = android.webkit.CookieManager.getInstance().getCookie(url); if (ck != null) r.addRequestHeader("Cookie", ck);
                r.addRequestHeader("User-Agent", ua); r.setMimeType(mime);
                r.setDestinationInExternalPublicDir(android.os.Environment.DIRECTORY_DOWNLOADS, android.webkit.URLUtil.guessFileName(url, cd, mime));
                r.setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                ((android.app.DownloadManager) getSystemService(DOWNLOAD_SERVICE)).enqueue(r);
                Toast.makeText(MainActivity.this, "⬇️ מוריד לתיקיית ההורדות…", Toast.LENGTH_SHORT).show();
            } catch (Exception e) { Toast.makeText(MainActivity.this, "⚠️ ההורדה לא התחילה", Toast.LENGTH_SHORT).show(); }
        });
        web.setWebChromeClient(new WebChromeClient() {
            // 21/11: חלונות "אישור / ביטול" של הדף – חלון של האפליקציה, בלי "בדף שבכתובת ..." (הבעלים: "לא נעים בעין")
            @Override public void onPermissionRequest(android.webkit.PermissionRequest r) { // 🎙️ רק לאתר שלנו, ורק מיקרופון
                runOnUiThread(() -> {
                    boolean ours = siteHost != null && siteHost.equals(r.getOrigin().getHost()), audio = java.util.Arrays.asList(r.getResources()).contains(android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE);
                    if (!ours || !audio) { r.deny(); return; }
                    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) r.grant(new String[] { android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE });
                    else { micReq = r; requestPermissions(new String[] { Manifest.permission.RECORD_AUDIO }, 77); }
                });
            }
            // 📎 24/11: צירוף קבצים / תמונות / סרטונים מהדף (צ'אט, עבודה) – קבצים, גלריה, מצלמה וצילום וידאו
            @Override public boolean onShowFileChooser(WebView v, android.webkit.ValueCallback<Uri[]> cb, WebChromeClient.FileChooserParams p) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb; camUri = null;
                Intent pick;
                try { pick = p.createIntent(); } catch (Exception e) { pick = new Intent(Intent.ACTION_GET_CONTENT); pick.setType("*/*"); }
                pick.addCategory(Intent.CATEGORY_OPENABLE);
                if (pick.getType() == null || pick.getType().isEmpty()) pick.setType("*/*");
                if (p.getMode() == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                java.util.ArrayList<Intent> extra = new java.util.ArrayList<>();
                try {
                    android.content.ContentValues cv = new android.content.ContentValues();
                    cv.put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "IMG_" + System.currentTimeMillis() + ".jpg");
                    cv.put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                    camUri = getContentResolver().insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                    if (camUri != null) { Intent cam = new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE); cam.putExtra(android.provider.MediaStore.EXTRA_OUTPUT, camUri); cam.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION); extra.add(cam); }
                } catch (Exception e) { camUri = null; }
                extra.add(new Intent(android.provider.MediaStore.ACTION_VIDEO_CAPTURE));
                Intent ch = Intent.createChooser(pick, "צירוף");
                ch.putExtra(Intent.EXTRA_INITIAL_INTENTS, extra.toArray(new Intent[0]));
                try { startActivityForResult(ch, 91); } catch (Exception e) { fileCb = null; cb.onReceiveValue(null); Toast.makeText(MainActivity.this, "אין אפליקציה לבחירת קבצים", Toast.LENGTH_SHORT).show(); return false; }
                return true;
            }
            @Override public boolean onJsAlert(WebView v, String url, String msg, android.webkit.JsResult r) {
                Ui.dialog(MainActivity.this).setMessage(msg).setPositiveButton("הבנתי", (d, w) -> r.confirm()).setOnCancelListener((d) -> r.confirm()).show(); return true; }
            @Override public boolean onJsConfirm(WebView v, String url, String msg, android.webkit.JsResult r) {
                Ui.dialog(MainActivity.this).setMessage(msg).setPositiveButton("אישור", (d, w) -> r.confirm()).setNegativeButton("ביטול", (d, w) -> r.cancel()).setOnCancelListener((d) -> r.cancel()).show(); return true; }
            @Override
            public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback cb) {
                if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) { cb.invoke(origin, true, false); return; }
                geoCb = cb; geoOrigin = origin;
                requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, 7);
            }
        });
        android.widget.FrameLayout root = new android.widget.FrameLayout(this); webRoot = root;
        root.addView(web, new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        cover = new android.widget.ImageView(this); cover.setVisibility(View.GONE); cover.setScaleType(android.widget.ImageView.ScaleType.FIT_XY); cover.setElevation(8);
        root.addView(cover, new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // 🔄 1/12 (הבעלים: "כפתור טעינה וריענון שמופיע תמיד ללא תלות בשרת"): כפתור של האפליקציה עצמה, מעל הדף – עובד גם כשהדף שבור
        // 1/12 (צילום מהבעלים: "הסימונים אחד על השני" – ישב על כפתורי המפה): פינה שמאלית תחתונה, קטן ושקוף יותר, וגרירה באצבע (המיקום נשמר)
        TextView rb = new TextView(this); rb.setText("⟳"); rb.setTextSize(18); rb.setTextColor(Color.WHITE); rb.setGravity(Gravity.CENTER); rb.setAlpha(0.4f); rb.setElevation(12);
        android.graphics.drawable.GradientDrawable rbg = new android.graphics.drawable.GradientDrawable(); rbg.setShape(android.graphics.drawable.GradientDrawable.OVAL); rbg.setColor(Color.parseColor("#2563eb")); rb.setBackground(rbg);
        rb.setContentDescription("טען מחדש מהשרת");
        rb.setOnClickListener(x -> { Toast.makeText(this, "🔄 טוען מחדש מהשרת", Toast.LENGTH_SHORT).show(); hardReload("בכפתור"); });
        android.widget.FrameLayout.LayoutParams rlp = new android.widget.FrameLayout.LayoutParams(Ui.dp(this, 34), Ui.dp(this, 34), Gravity.LEFT | Gravity.BOTTOM); rlp.leftMargin = Ui.dp(this, 6); rlp.bottomMargin = Ui.dp(this, 14);
        // 6/12 (צילום מהבעלים: הכפתור ישב על "עבודה" בשורת הלשוניות בטלפון): בטלפון – מעל שורת הלשוניות; מיקום ישן שנשמר בטלפון מתאפס פעם אחת
        if (!Prefs.carScreen(this)) { rlp.bottomMargin = Ui.dp(this, 96); android.content.SharedPreferences r0 = getSharedPreferences("gates", MODE_PRIVATE); if (!r0.getBoolean("rbFix612", false)) r0.edit().remove("rbX").remove("rbY").putBoolean("rbFix612", true).apply(); }
        android.content.SharedPreferences rbp = getSharedPreferences("gates", MODE_PRIVATE);
        rb.setTranslationX(rbp.getFloat("rbX", 0f)); rb.setTranslationY(rbp.getFloat("rbY", 0f));
        final float[] rbd = new float[5]; // x0, y0, tx0, ty0, moved
        rb.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN: rbd[0] = e.getRawX(); rbd[1] = e.getRawY(); rbd[2] = v.getTranslationX(); rbd[3] = v.getTranslationY(); rbd[4] = 0; v.setAlpha(0.8f); return true;
                case android.view.MotionEvent.ACTION_MOVE: {
                    float dx = e.getRawX() - rbd[0], dy = e.getRawY() - rbd[1];
                    if (rbd[4] == 0 && Math.hypot(dx, dy) < Ui.dp(this, 8)) return true;
                    rbd[4] = 1;
                    View p = (View) v.getParent(); int m = Ui.dp(this, 4);
                    float minX = -v.getLeft() + m, maxX = p.getWidth() - v.getRight() - m, minY = -v.getTop() + m, maxY = p.getHeight() - v.getBottom() - m;
                    v.setTranslationX(Math.max(minX, Math.min(maxX, rbd[2] + dx))); v.setTranslationY(Math.max(minY, Math.min(maxY, rbd[3] + dy)));
                    return true; }
                case android.view.MotionEvent.ACTION_UP:
                    v.setAlpha(0.4f);
                    if (rbd[4] == 1) rbp.edit().putFloat("rbX", v.getTranslationX()).putFloat("rbY", v.getTranslationY()).apply(); else v.performClick();
                    return true;
                case android.view.MotionEvent.ACTION_CANCEL: v.setAlpha(0.4f); return true;
            }
            return false;
        });
        // 8/12 (הבעלים: "ביקשתי כמה פעמים שתעיף את זה"): הכפתור הצף הוסר – הרענון רק בכפתור ⟳ למעלה בדף (GatesApp.hardReload)
        if (false) root.addView(rb, rlp);
        setContentView(root);
        applyChrome();
        web.loadUrl(start);
    }
    android.widget.FrameLayout webRoot;
    private long lastAutoReload = 0;
    private boolean servedGood = false;
    private final java.util.Set<String> goodNow = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final java.util.Map<String, Integer> useGood = new java.util.concurrent.ConcurrentHashMap<>();
    private java.io.File goodFile(String url) { java.io.File f = pageFile(url); return f == null ? null : new java.io.File(getFilesDir(), "good-" + f.getName()); }
    /** 🩹 1/12: הדשבורד / דף השערים מסמנים __uiOk בסוף הסקריפט הראשי. אם הדף ציפה לזה (__uiNeed) ולא הגיע – הדף נתקע (למשל עותק שבור) → טעינה מהשרת, לכל היותר פעם ב-2 דק' */
    private void checkStuck(final String url) {
        if (web == null || url == null || !url.contains("/gate/")) return;
        web.postDelayed(() -> {
            if (web == null || !url.equals(web.getUrl())) return;
            web.evaluateJavascript("window.__uiNeed?(window.__uiOk?2:1):0", r -> {
                if ("2".equals(r)) { // הדף עבד – זה "העותק האחרון שעבד"
                    if (goodNow.remove(url)) return; // מה שמוצג עכשיו הוא העותק הטוב עצמו – לא לדרוס אותו בעותק השבור
                    servedGood = false;
                    try { java.io.File f = shellFile(url), g = goodFile(url); if (f != null && g != null && f.exists()) java.nio.file.Files.copy(f.toPath(), g.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING); } catch (Exception e) { /* בלי */ }
                    return;
                }
                if (!"1".equals(r) || System.currentTimeMillis() - lastAutoReload < 120000) return;
                lastAutoReload = System.currentTimeMillis();
                java.io.File g = goodFile(url);
                if (g != null && g.exists() && !servedGood) { servedGood = true; useGood.put(url, 1); LocalEngine.log("🩹 הדף נתקע – חוזר לעותק האחרון שעבד"); web.loadUrl(url); }
                else { servedGood = false; hardReload("אוטומטית – הדף נתקע"); }
            });
        }, 7000);
    }
    /** טעינה מחדש מהשרת: מוחק את עותקי המבנה (shell-) ועוקף את המטמון של הדפדפן לטעינה הזו */
    void hardReload(String why) {
        if (web == null) return;
        String u = web.getUrl(); if (u == null || u.startsWith("about:") || u.startsWith("data:")) return;
        try { for (java.io.File f : getFilesDir().listFiles()) if (f.getName().startsWith("shell-")) f.delete(); } catch (Exception e) { /* אין */ }
        shellAt.clear();
        LocalEngine.log("🔄 טעינה מחדש מהשרת (" + why + ")");
        if (online()) { savedShown = false; offlineShown = false; web.getSettings().setCacheMode(WebSettings.LOAD_NO_CACHE); web.postDelayed(() -> { if (web != null && online()) web.getSettings().setCacheMode(WebSettings.LOAD_DEFAULT); }, 5000); }
        web.loadUrl(u);
    }
    /** 🌗 25/11: רקע הדף (מה שרואים רגע בין דפים), שורת המצב ומסגרת – לפי מצב התצוגה, בלי הבזק לבן בלילה */
    void applyChrome() {
        boolean d = Ui.dark(this); Ui.theme(this);
        int bg = Color.parseColor(d ? "#0B1220" : "#EEF2F7");
        if (web != null) web.setBackgroundColor(bg);
        if (webRoot != null) webRoot.setBackgroundColor(bg);
        getWindow().getDecorView().setBackgroundColor(bg);
        getWindow().setStatusBarColor(Color.parseColor(d ? "#0B1220" : "#1E3A8A"));
    }

    // 🎞️ מעבר חלק בין דפים (25/11, הבעלים: "המעברים ממש לא חלקים, לא נראה אפליקציה רצינית"): בזמן מעבר בין דף השערים לדשבורד –
    // "צילום" של המסך הנוכחי מעל הדף, הדף החדש נטען מתחתיו, וכשהוא מוכן לתצוגה הצילום מחליק הצידה והדף החדש נכנס (בלי לבן ובלי קפיצה).
    // dir = 1: הדף הנוכחי זז ימינה והחדש נכנס משמאל; -1: להפך. אם הדף לא מוכן תוך 2.5 שניות – מחליקים בכל מקרה.
    android.widget.ImageView cover; int slideDir = 0; long slideAt = 0;
    void slideStart(int dir) {
        if (web == null || cover == null || web.getWidth() == 0) return;
        try {
            android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(web.getWidth(), web.getHeight(), android.graphics.Bitmap.Config.RGB_565);
            web.draw(new android.graphics.Canvas(bm));
            cover.animate().cancel(); web.animate().cancel();
            cover.setImageBitmap(bm); cover.setTranslationX(0); cover.setVisibility(View.VISIBLE);
            slideDir = dir == 0 ? 1 : dir; slideAt = System.currentTimeMillis();
            final long at = slideAt;
            web.postDelayed(() -> { if (slideAt == at) slideEnd(); }, 2500);
        } catch (Throwable e) { cover.setVisibility(View.GONE); slideDir = 0; }
    }
    void slideEnd() {
        if (slideDir == 0 || cover == null || web == null) return;
        int w = web.getWidth(), d = slideDir; slideDir = 0; slideAt = 0;
        android.view.animation.DecelerateInterpolator ip = new android.view.animation.DecelerateInterpolator(1.6f);
        web.setTranslationX(-d * w * 0.3f);
        web.animate().translationX(0).setDuration(280).setInterpolator(ip).start();
        cover.animate().translationX(d * w).setDuration(280).setInterpolator(ip).withEndAction(() -> { cover.setVisibility(View.GONE); cover.setImageDrawable(null); cover.setTranslationX(0); }).start();
    }
    /** מעבר לדף אחר באתר שלנו עם החלקה (מהדף: GatesApp.nav) */
    void slideTo(String url, int dir) {
        if (Prefs.carScreen(this)) LocalEngine.log("🧭 החלקה לדשבורד (נעול: " + (CarLock.needed(this) ? "כן" : "לא") + ")");
        if (web == null || url == null || !url.startsWith("https://")) return;
        if (CarLock.needed(this) && !CarLock.isGatesPage(this, url)) { askUnlock(url); return; }
        String cur = web.getUrl();
        if (cur != null && samePage(cur, url)) { web.loadUrl(url); return; }
        slideStart(dir); web.loadUrl(url);
    }
    static boolean samePage(String a, String b) { int i = a.indexOf('#'), j = b.indexOf('#'); return (i < 0 ? a : a.substring(0, i)).equals(j < 0 ? b : b.substring(0, j)); }

    /** פונקציות שהדף יכול לקרוא: window.GatesApp.openSettings() וכו'. */
    volatile String siteHost = null, pageHost = ""; // 🔒 A4 (21/11): הגשר פועל רק כשהדף הראשי הוא מהאתר שלנו
    class Bridge {
        private boolean ok() { return siteHost != null && siteHost.equals(pageHost); }
        /** 🔐 13/12: נעילה / פתיחה של הרכב רק בטביעת אצבע – המפתח הציבורי לחיבור, וחתימה על אתגר מהשרת (CarBio) */
        @JavascriptInterface public String carKey() { return ok() ? CarBio.publicKey() : ""; }
        @JavascriptInterface public void carSign(String title, String challenge) {
            if (!ok() || challenge == null || challenge.length() > 200) return;
            runOnUiThread(() -> CarBio.sign(MainActivity.this, title == null ? "הרכב" : title, challenge, (sig, err) -> {
                if (web != null) web.evaluateJavascript("window.__gaCarSig && __gaCarSig(" + org.json.JSONObject.quote(sig) + ", " + org.json.JSONObject.quote(err) + ")", null); }));
        }
        private boolean has(String p) { return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED; }
        @JavascriptInterface public void openAlarm() { if (!ok()) return; runOnUiThread(() -> startActivity(new Intent(MainActivity.this, Alarm.SetActivity.class))); } // ⏰ 13/12: כפתור בכלים בדף הבית
        @JavascriptInterface public void openSettings() { if (!ok()) return; runOnUiThread(() -> startActivity(new Intent(MainActivity.this, SettingsActivity.class))); }
        @JavascriptInterface public boolean broadcasting() { return LocService.running; }
        @JavascriptInterface public String state() { return LocService.state; }
        @JavascriptInterface public void start(int minutes) { if (!ok()) return; runOnUiThread(() -> LocService.start(MainActivity.this, "ידני", Math.max(5, Math.min(minutes, 240)))); }
        @JavascriptInterface public void stop() { if (!ok()) return; runOnUiThread(() -> LocService.stop(MainActivity.this)); }
        @JavascriptInterface public String cars() { return String.valueOf(Prefs.cars(MainActivity.this).size()); }
        @JavascriptInterface public boolean auto() { return Prefs.auto(MainActivity.this); }
        /** 🧭 30/11: מסלול ההגדרה בדף השערים – מצב כל מה שצריך לפתיחה אוטומטית (כמו מסך ההגדרות) */
        @JavascriptInterface public String setup() {
            int v = android.os.Build.VERSION.SDK_INT; boolean car = Prefs.carScreen(MainActivity.this);
            boolean fine = has(Manifest.permission.ACCESS_FINE_LOCATION), bg = v < 29 || has(Manifest.permission.ACCESS_BACKGROUND_LOCATION);
            boolean bt = car || v < 31 || has(Manifest.permission.BLUETOOTH_CONNECT), nt = v < 33 || has(Manifest.permission.POST_NOTIFICATIONS);
            boolean batt = getSystemService(android.os.PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());
            return "{\"fine\":" + fine + ",\"bg\":" + bg + ",\"bt\":" + bt + ",\"nt\":" + nt + ",\"batt\":" + batt + ",\"cars\":" + Prefs.cars(MainActivity.this).size() + ",\"auto\":" + Prefs.auto(MainActivity.this) + ",\"car\":" + car + "}";
        }
        /** 🧭 תיקון של פריט אחד מהרשימה */
        @JavascriptInterface public void fix(String w) {
            if (!ok() || w == null) return;
            runOnUiThread(() -> {
                int v = android.os.Build.VERSION.SDK_INT; boolean fine = has(Manifest.permission.ACCESS_FINE_LOCATION);
                try {
                    switch (w) {
                        case "fine": requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, 2); break;
                        case "bg": if (!fine) requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, 2);
                            else if (v >= 30) { Toast.makeText(MainActivity.this, "בוחרים: מיקום ← \"לאפשר כל הזמן\"", Toast.LENGTH_LONG).show(); startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))); }
                            else requestPermissions(new String[]{Manifest.permission.ACCESS_BACKGROUND_LOCATION}, 3); break;
                        case "bt": if (v >= 31) requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, 1); break;
                        case "nt": if (v >= 33) requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 4); break;
                        case "batt": try { startActivity(new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName()))); }
                            catch (Exception e) { startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))); } break;
                        case "auto": Prefs.setAuto(MainActivity.this, true); Toast.makeText(MainActivity.this, "✅ פתיחה אוטומטית הודלקה", Toast.LENGTH_SHORT).show(); break;
                        default: startActivity(new Intent(MainActivity.this, SettingsActivity.class)); // "car" – בחירת הבלוטות' של הרכב
                    }
                } catch (Exception e) { startActivity(new Intent(MainActivity.this, SettingsActivity.class)); }
            });
        }
        @JavascriptInterface public String lastFix() { long a = (System.currentTimeMillis() - LocService.lastAt) / 1000; return LocService.lastAt == 0 || !LocService.running ? "" : "{\"lat\":" + LocService.lastLat + ",\"lon\":" + LocService.lastLon + ",\"age\":" + a + "}"; }
        @JavascriptInterface public void hardReload() { if (!ok()) return; runOnUiThread(() -> MainActivity.this.hardReload("כפתור למעלה")); } // ⟳ 8/12: טעינה מלאה מהשרת מהכפתור בדף
        @JavascriptInterface public boolean carScreen() { return Prefs.carScreen(MainActivity.this); }
        @JavascriptInterface public void pairScan() { if (!ok()) return; runOnUiThread(() -> Pair.scan(MainActivity.this)); }
        @JavascriptInterface public void checkUpdate() { if (!ok()) return; runOnUiThread(() -> Updater.check(MainActivity.this, false)); }
        @JavascriptInterface public String version() { return Updater.currentName(MainActivity.this); }
        /** דף הכניסה עם מספר טלפון (/join) מחזיר את הקישור האישי – נשמר כמו קישור שנלחץ בוואטסאפ (18/11) */
        @JavascriptInterface public void saveLink(String u) { if (!ok()) return; if (Prefs.valid(u)) runOnUiThread(() -> { if (CarSafe.hasKey(MainActivity.this) && (web == null || web.getUrl() == null || !web.getUrl().contains("/join"))) return; /* 🔑 26/12: הדשבורד לא מחליף את המפתח של הרכב */ Prefs.setUrl(MainActivity.this, u); show(); }); }
        /** דף השערים: המשתמש שינה הגדרה (מיקום / מרחק / שערים) – הטלפון יעדכן את הנתונים השמורים בנסיעה הבאה */
        @JavascriptInterface public void gatesChanged() { if (!ok()) return; getSharedPreferences("gates", MODE_PRIVATE).edit().putBoolean("stDirty", true).apply(); }
        /** 📧 קישור מייל מהדף: ישר לאפליקציית Gmail (בלי לעבור דרך הדפדפן הפנימי) – 18/11 */
        @JavascriptInterface public void openMail(String url) { if (!ok()) return;
            runOnUiThread(() -> {
                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage("com.google.android.gm")); return; } catch (Exception e) { /* Gmail לא מקבל את הקישור */ }
                Intent g = getPackageManager().getLaunchIntentForPackage("com.google.android.gm");
                if (g != null) { startActivity(g); return; }
                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (Exception e) { Toast.makeText(MainActivity.this, "אין אפליקציה שפותחת את זה", Toast.LENGTH_SHORT).show(); }
            });
        }
        /** 🔔 עדכון לאפליקציה – לפעמון בדשבורד: peek = בדיקה ברקע; updateAvail = "עדכון N" אם יש חדש, אחרת ריק; installUpdate = הורדה והתקנה */
        /** 📤 "שלח עכשיו לבדיקה" בדשבורד: היומן שעוד לא נשלח – לשרת מיד */
        // 🏃 אימון (21/11) – דף "הכושר שלי" בדשבורד
        @JavascriptInterface public void localClips() { if (!ok()) return; runOnUiThread(() -> startActivity(new Intent(MainActivity.this, ClipsActivity.class))); } // 🎥 22/11: מהכרטיס, בלי אינטרנט
        @JavascriptInterface public void snap(String note) { if (!ok()) return; runOnUiThread(() -> Snap.take(MainActivity.this, note)); } // 📸 22/11
        @JavascriptInterface public String netInfo() { return Prefs.carScreen(MainActivity.this) ? Net.status(MainActivity.this) : ""; } // 📶 22/11
        @JavascriptInterface public String wkTrack(int from) { return WorkoutService.track(from); } // 🗺️ המסלול של האימון הנוכחי (מנקודה from)
        // 📅 יומן גוגל / 🔎 גוגל (פיננסים) – באפליקציה עצמה, לא באתר (21/11)
        @JavascriptInterface public void calendar() { if (!ok()) return; runOnUiThread(() -> {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("content://com.android.calendar/time/" + System.currentTimeMillis())).setPackage("com.google.android.calendar")); return; } catch (Exception e) { /* אין */ }
            Intent g = getPackageManager().getLaunchIntentForPackage("com.google.android.calendar"); if (g != null) { startActivity(g); return; }
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://calendar.google.com"))); } catch (Exception e) { /* אין */ } }); }
        @JavascriptInterface public void gsearch(String q) { if (!ok()) return; final String qq = q == null ? "" : q.length() > 120 ? q.substring(0, 120) : q; runOnUiThread(() -> {
            try { startActivity(new Intent(Intent.ACTION_WEB_SEARCH).putExtra(android.app.SearchManager.QUERY, qq).setPackage("com.google.android.googlequicksearchbox")); return; } catch (Exception e) { /* אין אפליקציית גוגל */ }
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(qq)))); } catch (Exception e) { /* אין */ } }); }
        @JavascriptInterface public void wkStart(String t) { if (!ok()) return; runOnUiThread(() -> WorkoutService.begin(MainActivity.this, t)); }
        @JavascriptInterface public void wkPause() { if (!ok()) return; WorkoutService.togglePause(); }
        @JavascriptInterface public void wkStop() { if (!ok()) return; runOnUiThread(() -> WorkoutService.finish(MainActivity.this)); }
        @JavascriptInterface public String wkState() { return WorkoutService.state(MainActivity.this); }
        // 🎙️ 15/12: הקלטת פגישה ברקע (MeetingRecService) – מהכפתור בדשבורד ומהפס האדום
        @JavascriptInterface public String mtgStart() { if (!ok()) return "no"; return MeetingRecService.begin(MainActivity.this); }
        @JavascriptInterface public String mtgCont(String root) { if (!ok()) return "no"; return MeetingRecService.begin(MainActivity.this, root); } // ⏯️ 22/12: המשך פגישה, גם כזו שהתחילה במכשיר אחר
        @JavascriptInterface public void mtgPause() { if (!ok()) return; MeetingRecService.togglePause(MainActivity.this); }
        @JavascriptInterface public void mtgStop() { if (!ok()) return; MeetingRecService.finish(MainActivity.this); }
        /** 📻 20/12: רדיו – נגן באפליקציה (ממשיך כשהמסך כבוי, באנדרואיד אוטו ובהתראה) */
        @JavascriptInterface public String radioIds() { StringBuilder b = new StringBuilder(); for (RadioService.St s : RadioService.stations(MainActivity.this)) b.append(s.id).append(','); return b.toString(); }
        @JavascriptInterface public void radioPlay(String id) { if (ok() && id != null && id.matches("[a-z0-9]{1,20}")) RadioService.play(MainActivity.this, id); }
        @JavascriptInterface public void radioStop() { if (ok()) RadioService.stop(MainActivity.this); }
        @JavascriptInterface public String radioState() { return RadioService.stateJson(); }
        @JavascriptInterface public void radioFav(String csv) { if (ok() && csv != null && csv.length() < 2000) RadioService.setFavs(MainActivity.this, csv); }
        @JavascriptInterface public String mtgState() { return MeetingRecService.state(MainActivity.this); }
        @JavascriptInterface public void uploadLog() { if (!ok()) return; LocalEngine.log("📤 נשלח לבדיקה מהדשבורד"); final android.content.Context x = getApplicationContext(); new Thread(() -> LocalEngine.upload(x)).start(); }
        /** מצב קצר לשורת המצב בראש הדף: האם משדר, למה לא, ומה קרה אחרון */
        @JavascriptInterface public String lastLog() { synchronized (LocalEngine.LOG) { return LocalEngine.LOG.isEmpty() ? "" : LocalEngine.LOG.get(0); } }
        @JavascriptInterface public boolean local() { return Prefs.local(MainActivity.this); }
        @JavascriptInterface public void peekUpdate() { if (!ok()) return; Updater.peek(); }
        @JavascriptInterface public String updateAvail() { int k = Updater.known; return k > Updater.current(MainActivity.this) ? "עדכון " + Math.max(1, k - Updater.BASE) : ""; }
        @JavascriptInterface public void installUpdate() { if (!ok()) return; runOnUiThread(() -> Updater.install(MainActivity.this)); }
        @JavascriptInterface public void micPerm() { if (!ok()) return; // 🎙️ (22/11): הרשאת מיקרופון מאנדרואיד לפני הקלטה בדף; התשובה ב-window.__gaMic
            runOnUiThread(() -> {
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) micDone(true);
                else requestPermissions(new String[] { Manifest.permission.RECORD_AUDIO }, 78);
            });
        }
        /** 🎵 (25/11): בזמן הקלטה בדף – עוצר את המוזיקה (כמו שיחת טלפון); false = משחרר והמוזיקה חוזרת */
        @JavascriptInterface public void prefetch(String u) { if (!ok() || u == null) return; try { if (shellUrl(Uri.parse(u))) refreshShell(u, 600000); } catch (Exception e) { /* בלי */ } } // ⚡ 25/11: עותק מראש של הדשבורד (להחלקה מדף השערים)
        /** 🌗 (25/11): מצב לילה של המכשיר / הרכב – לדף, במצב תצוגה "לפי המערכת" */
        @JavascriptInterface public boolean night() { return isNight(); }
        /** 🌗 25/11: הבחירה מהדף נשמרת גם לאפליקציה – הרקע בין דפים, המסכים של האפליקציה והחלונות */
        @JavascriptInterface public void setUiMode(String m) { if (m == null || !m.matches("light|dark|system")) return; getSharedPreferences("gates", MODE_PRIVATE).edit().putString("uiMode", m).apply(); runOnUiThread(MainActivity.this::applyChrome); }
        /** 🔐 26/11: מעבר לחתימה חדשה – האם כבר עברנו, והפעלה (ברכב לבד; בטלפון – הורדה + הסרה + התקנה) */
        /** 📥 26/11 (הבעלים: "האקסל שיורד מהדוח יורד בלי הערות"): קובץ שהדף יצר (אקסל עם הערות, PDF) – נשמר בתיקיית ההורדות ונפתח מיד */
        @JavascriptInterface public void saveFile(String name, String mime, String b64) { if (!ok()) return; runOnUiThread(() -> saveDownload(name, mime, b64)); }
        /** 🛡️ 26/11 (הבעלים: "האפליקציה צריכה לדעת שאני המנהל תמיד"): הדף נותן את קישור הדשבורד רק לבעלים – נשמר כמצב מנהל לבד */
        @JavascriptInterface public void setDash(String u) { if (!ok() || !Prefs.isDash(u) || u.equals(Prefs.admin(MainActivity.this))) return;
            Prefs.setAdmin(MainActivity.this, u); if (!Prefs.carScreen(MainActivity.this)) Prefs.setAdminView(MainActivity.this, true); LocalEngine.log("🛡️ מצב מנהל נשמר לבד (קישור הבעלים)"); }
        /** 🔒 30/11: כניסה של מי שאינו הבעלים (דף הכניסה עם מספר טלפון) – מוחק מצב מנהל וכל כניסה שמורה לדשבורד במכשיר */
        @JavascriptInterface public void clearAdmin() { if (!ok()) return; runOnUiThread(() -> wipeAdmin(MainActivity.this)); }
        @JavascriptInterface public boolean newKey() { return Migrate.onNewKey(MainActivity.this); }
        @JavascriptInterface public void migrate() { if (!ok()) return; java.util.function.Consumer<String> say = (m) -> runOnUiThread(() -> { if (web != null) web.evaluateJavascript("window.__gaMig && __gaMig(" + org.json.JSONObject.quote(m) + ")", null); });
            if (Prefs.carScreen(MainActivity.this)) Migrate.runCar(MainActivity.this, say); else Migrate.runPhone(MainActivity.this, say); }
        @JavascriptInterface public void nav(String url, int dir) { if (!ok()) return; runOnUiThread(() -> slideTo(url, dir)); } // 🎞️ 25/11: מעבר עם החלקה (ההחלקה בדף השערים)
        @JavascriptInterface public void musicPause(boolean on) { if (!ok()) return; runOnUiThread(() -> audioFocus(on)); }
        /** 🗣️ (25/11): הכתבה חיה בצ'אט – הדף מקבל את הטקסט תוך כדי דיבור ב-window.__gaDict(סוג, טקסט) */
        @JavascriptInterface public boolean dictOk() { return android.speech.SpeechRecognizer.isRecognitionAvailable(MainActivity.this); }
        @JavascriptInterface public void dictStart() { if (!ok()) return; runOnUiThread(MainActivity.this::dictBegin); }
        @JavascriptInterface public void dictStop() { if (!ok()) return; runOnUiThread(MainActivity.this::dictEnd); }
        /** 🚗 (25/11): BYD מבטלת "הפעלה אוטומטית" אחרי כל עדכון – הדף מציג תזכורת פעם אחת לכל גרסה, רק במסך הרכב */
        @JavascriptInterface public boolean autostartNote() { return Prefs.carScreen(MainActivity.this) && getSharedPreferences("gates", MODE_PRIVATE).getInt("asVer", 0) != Updater.current(MainActivity.this); }
        @JavascriptInterface public void autostartAck() { getSharedPreferences("gates", MODE_PRIVATE).edit().putInt("asVer", Updater.current(MainActivity.this)).apply(); LocalEngine.log("🚗 הפעלה אוטומטית: הבעלים סימן שאישר אחרי העדכון"); }
        @JavascriptInterface public String openAutostart() { if (!ok()) return ""; WakeAccess w = WakeAccess.inst; if (w != null && Prefs.carScreen(MainActivity.this) && AutoStart.start(w, "מהכפתור")) return "auto"; return openAutostartScreen(); } // 🚗 25/11: יש נגישות – מדליק לבד
        @JavascriptInterface public boolean lockOpen() { return Prefs.lock(MainActivity.this) == 1; }
        @JavascriptInterface public void auth(String id) { if (!ok()) return;
            final String i = String.valueOf(id).replaceAll("[^A-Za-z0-9]", "");
            runOnUiThread(() -> Lock.auth(MainActivity.this, "פתיחת שער",
                    () -> { if (web != null) web.evaluateJavascript("window.__gaAuth && __gaAuth('" + i + "', true)", null); },
                    () -> { if (web != null) web.evaluateJavascript("window.__gaAuth && __gaAuth('" + i + "', false)", null); }));
        }
    }

    void saveDownload(String name, String mime, String b64) {
        try {
            byte[] data = android.util.Base64.decode(b64, android.util.Base64.DEFAULT);
            String nm = (name == null || name.trim().isEmpty() ? "קובץ" : name.replaceAll("[\\\\/:*?\"<>|]", "_"));
            android.content.ContentValues cv = new android.content.ContentValues();
            cv.put(android.provider.MediaStore.Downloads.DISPLAY_NAME, nm); cv.put(android.provider.MediaStore.Downloads.MIME_TYPE, mime);
            Uri u = getContentResolver().insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            try (java.io.OutputStream o = getContentResolver().openOutputStream(u)) { o.write(data); }
            Toast.makeText(this, "✅ נשמר בתיקיית ההורדות: " + nm, Toast.LENGTH_LONG).show();
            LocalEngine.log("📥 נשמר קובץ: " + nm + " (" + data.length / 1024 + "KB)");
            try { startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(u, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)); } catch (Exception e) { /* אין אפליקציה שפותחת – נשאר בהורדות */ }
        } catch (Exception e) { Toast.makeText(this, "⚠️ השמירה נכשלה", Toast.LENGTH_LONG).show(); LocalEngine.log("📥 שמירת קובץ נכשלה: " + e.getClass().getSimpleName()); }
    }

    void micDone(boolean granted) {
        if (web != null) web.evaluateJavascript("window.__gaMic && __gaMic(" + granted + ")", null);
    }

    /** 🎵 (25/11): "פוקוס שמע" זמני – נגן המוזיקה (ברכב / בטלפון) עוצר, ובשחרור ממשיך */
    android.media.AudioFocusRequest musicReq = null;
    boolean mediaPaused = false;
    static void mediaKey(android.media.AudioManager am, int code) {
        try { am.dispatchMediaKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code)); am.dispatchMediaKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, code)); } catch (Exception e) { }
    }
    void audioFocus(boolean on) {
        android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
        if (am == null) return;
        try {
            if (on) {
                if (musicReq != null) return;
                musicReq = new android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                        .setAudioAttributes(new android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_ASSISTANT).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
                        .setOnAudioFocusChangeListener(c -> { }).build();
                int r = am.requestAudioFocus(musicReq);
                // 25/11 (הבעלים: "ההקלטה לא עוצרת את השירים"): נגן הרכב מתעלם מבקשת השקט – לוחצים "השהה" כמו בכפתור בהגה, ובסיום "נגן"
                mediaPaused = am.isMusicActive();
                if (mediaPaused) mediaKey(am, android.view.KeyEvent.KEYCODE_MEDIA_PAUSE);
                LocalEngine.log("🎵 הקלטה: בקשת שקט " + (r == android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED ? "אושרה" : "נדחתה") + (mediaPaused ? " · נשלח השהה לנגן" : " · לא התנגנה מוזיקה"));
            } else if (musicReq != null) { am.abandonAudioFocusRequest(musicReq); musicReq = null; if (mediaPaused) { mediaPaused = false; mediaKey(am, android.view.KeyEvent.KEYCODE_MEDIA_PLAY); } }
        } catch (Exception e) { musicReq = null; }
    }

    // 🗣️ הכתבה חיה (25/11, הבעלים: "תמלול בלייב, כמו שהמקלדת מתמללת") – זיהוי הדיבור של גוגל במכשיר, עברית.
    // ממשיך להקשיב עד שלוחצים שוב (אחרי כל משפט מתחיל מחדש), לכל היותר 3 דקות. אין הקלטה ששומרים או שולחים לשרת.
    android.speech.SpeechRecognizer dictSr = null; boolean dictOn = false; String dictText = ""; long dictAt = 0;
    final android.os.Handler dictH = new android.os.Handler(android.os.Looper.getMainLooper());
    void dictJs(String type, String text) { if (web != null) web.evaluateJavascript("window.__gaDict && __gaDict('" + type + "', " + org.json.JSONObject.quote(text == null ? "" : text) + ")", null); }
    static String dictFirst(Bundle b) { java.util.ArrayList<String> r = b == null ? null : b.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION); return r == null || r.isEmpty() ? "" : r.get(0).trim(); }
    String dictJoin(String t) { return t.isEmpty() ? dictText : dictText.isEmpty() ? t : dictText + " " + t; }
    void dictListen() {
        if (dictSr == null) return;
        Intent i = new Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "he-IL");
        i.putExtra(android.speech.RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(android.speech.RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        try { dictSr.startListening(i); } catch (Exception e) { dictFinish("err", "start"); }
    }
    void dictBegin() {
        if (!android.speech.SpeechRecognizer.isRecognitionAvailable(this)) { LocalEngine.log("🗣️ אין זיהוי דיבור במכשיר"); dictJs("err", "none"); return; }
        dictFinish(null, null);
        dictOn = true; dictText = ""; dictAt = System.currentTimeMillis();
        dictSr = android.speech.SpeechRecognizer.createSpeechRecognizer(this);
        dictSr.setRecognitionListener(new android.speech.RecognitionListener() {
            @Override public void onReadyForSpeech(Bundle b) { dictJs("ready", dictText); }
            @Override public void onPartialResults(Bundle b) { String t = dictFirst(b); if (!t.isEmpty()) dictJs("partial", dictJoin(t)); }
            @Override public void onResults(Bundle b) {
                dictText = dictJoin(dictFirst(b));
                if (dictOn && System.currentTimeMillis() - dictAt < 180000) { dictJs("partial", dictText); dictH.postDelayed(MainActivity.this::dictListen, 150); } // ממשיכים למשפט הבא
                else dictFinish("end", dictText);
            }
            @Override public void onError(int e) {
                boolean quiet = e == android.speech.SpeechRecognizer.ERROR_NO_MATCH || e == android.speech.SpeechRecognizer.ERROR_SPEECH_TIMEOUT;
                if (dictOn && quiet && System.currentTimeMillis() - dictAt < 180000) { dictH.postDelayed(MainActivity.this::dictListen, 150); return; } // שתיקה – ממשיכים להקשיב
                if (!dictOn || quiet) { dictFinish("end", dictText); return; }
                LocalEngine.log("🗣️ הכתבה נעצרה – שגיאה " + e); dictFinish("err", String.valueOf(e));
            }
            @Override public void onBeginningOfSpeech() { }
            @Override public void onRmsChanged(float v) { }
            @Override public void onBufferReceived(byte[] b) { }
            @Override public void onEndOfSpeech() { }
            @Override public void onEvent(int t, Bundle b) { }
        });
        dictListen();
    }
    /** לחיצה שנייה: מסיימים את המשפט האחרון (התוצאה מגיעה ב-onResults); אם לא הגיעה תוך 3 שניות – סוגרים בכל מקרה */
    void dictEnd() {
        if (dictSr == null) { dictJs("end", dictText); return; }
        dictOn = false; dictH.removeCallbacksAndMessages(null);
        try { dictSr.stopListening(); } catch (Exception e) { }
        dictH.postDelayed(() -> { if (dictSr != null) dictFinish("end", dictText); }, 3000);
    }
    void dictFinish(String type, String text) {
        dictOn = false; dictH.removeCallbacksAndMessages(null);
        if (dictSr != null) { try { dictSr.destroy(); } catch (Exception e) { } dictSr = null; }
        if (type != null) dictJs(type, text);
    }

    /** 🚗 (25/11): פותח את מסך "ניהול הפעלה אוטומטית" של BYD; אם אין – את מסך פרטי האפליקציה. מחזיר מה נפתח (לדף וליומן) */
    String openAutostartScreen() {
        String[] pk = { "com.byd.appstartmanagement" };
        for (String p : pk) {
            try { Intent i = getPackageManager().getLaunchIntentForPackage(p); if (i != null) { startActivity(i); LocalEngine.log("🚗 נפתח מסך ההפעלה האוטומטית של BYD"); return "byd"; } } catch (Exception e) { }
        }
        try { startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))); LocalEngine.log("🚗 אין מסך הפעלה אוטומטית של BYD – נפתח מסך פרטי האפליקציה"); return "app"; }
        catch (Exception e) { LocalEngine.log("🚗 לא נפתח אף מסך הגדרות (" + e.getClass().getSimpleName() + ")"); return ""; }
    }

    boolean isNight() { return (getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES; }
    Boolean lastNight = null;
    /** 🌗 (25/11): הרכב עבר יום / לילה – הדף מתעדכן מיד (בלי לטעון מחדש), וביומן שורה אחת בכל שינוי */
    @Override public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        boolean n = isNight();
        if (lastNight == null || lastNight != n) { lastNight = n; LocalEngine.log("🌗 מצב " + (n ? "לילה" : "יום") + " במערכת"); }
        if (web != null) web.evaluateJavascript("window.__gaNight && __gaNight()", null);
        applyChrome();
    }

    @Override
    protected void onDestroy() { audioFocus(false); dictFinish(null, null); super.onDestroy(); }

    @Override
    public void onBackPressed() {
        // 🧭 21/12: בדשבורד – הדף מחליט (bkCan): יש חלון / מסך לחזור ממנו = חזור; בבית בלי חלון = "לחץ שוב ליציאה" (לא חוזרים לעותק ישן של הדף)
        if (web != null && web.getUrl() != null && Prefs.isDash(Prefs.admin(this)) && samePage(web.getUrl(), Prefs.admin(this))) {
            web.evaluateJavascript("window.bkCan?bkCan():-1", r -> {
                if ("1".equals(r)) { web.goBack(); return; }
                if ("0".equals(r)) { long n = System.currentTimeMillis(); if (n - backAt < 2500) { backAt = 0; MainActivity.super.onBackPressed(); } else { backAt = n; Toast.makeText(this, "לחץ שוב ליציאה", Toast.LENGTH_SHORT).show(); } return; }
                backOld();
            });
            return;
        }
        backOld();
    }
    private void backOld() {
        if (web != null && web.canGoBack()) {
            try { android.webkit.WebBackForwardList h = web.copyBackForwardList(); int i = h.getCurrentIndex(); if (i > 0 && !samePage(h.getItemAtIndex(i).getUrl(), h.getItemAtIndex(i - 1).getUrl())) slideStart(-1); } catch (Exception e) { }
            web.goBack();
        } else super.onBackPressed();
    }

    @Override
    protected void onStop() { // 📲 28/12: יוצאים מהאפליקציה – הווידג'טים מתעדכנים (משימה שנסגרה, מצב הרכב)
        super.onStop();
        Widgets.refresh(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (getIntent() == null || !getIntent().getBooleanExtra("minimize", false)) AutoHealth.onOpen(this); // 🚨 13/12: נפתחה ידנית בהדלקה שבה לא עלתה לבד – הודעה ותיקון
        if (WakeAccess.inst != null) AutoStart.afterUpdate(WakeAccess.inst); // 1/12: גם בפתיחת האפליקציה – אם שירות הנגישות התחבר לפני שהגרסה הוחלפה
        CarCheck.run(this, "בפתיחת האפליקציה"); // רכב מחובר אבל לא משדר – מתחילים
        if (getIntent() != null && getIntent().getBooleanExtra("minimize", false)) { getIntent().removeExtra("minimize"); moveTaskToBack(true); } // 24/11: נפתחה ברקע בהתנעה – חוזרים לרקע
        if (Prefs.carScreen(this)) { // 24/11 (הבעלים): האפליקציה מבקשת בעצמה "פעולה ברקע" – בלי זה BYD עוצרת אותה בכיבוי והיא לא מתחילה לבד בהתנעה
            try { android.os.PowerManager pm = getSystemService(android.os.PowerManager.class); android.content.SharedPreferences sp = getSharedPreferences("gates", MODE_PRIVATE);
                if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName()) && sp.getInt("battAskN", 0) < 2 && System.currentTimeMillis() - sp.getLong("battAsk", 0) > 6 * 3600000L) { // 24/11: המסך לא נתמך ברכב ("המדיה לא נתמכת") – מנסים פעמיים בלבד
                    sp.edit().putInt("battAskN", sp.getInt("battAskN", 0) + 1).apply();
                    sp.edit().putLong("battAsk", System.currentTimeMillis()).apply(); LocalEngine.log("🔋 מבקש הרשאת פעולה ברקע");
                    startActivity(new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName()))); }
            } catch (Exception e) { LocalEngine.log("🔋 אין מסך הרשאת פעולה ברקע במערכת הזו (" + e.getClass().getSimpleName() + ")"); }
        }
        if (web != null && CarLock.needed(this) && web.getUrl() != null && !CarLock.isGatesPage(this, web.getUrl()) && Prefs.valid(Prefs.url(this))) web.loadUrl(Prefs.url(this)); // 🔐 הרכב כבה (נעול שוב) – חזרה לדף השערים
        // נעילה בכל כניסה (אם נבחרה): אחרי דקה מחוץ לאפליקציה – שוב אימות
        if (web != null && Prefs.lock(this) == 2 && !authing && System.currentTimeMillis() - unlockedAt > 60000) {
            authing = true; web.setVisibility(View.INVISIBLE);
            Lock.auth(this, "כניסה לשערים",
                    () -> { authing = false; unlockedAt = System.currentTimeMillis(); web.setVisibility(View.VISIBLE); },
                    () -> { authing = false; finish(); });
        }
        if (web != null) web.evaluateJavascript("window.appRefresh && appRefresh()", null);
    }

    @Override
    protected void onActivityResult(int code, int rc, Intent data) {
        super.onActivityResult(code, rc, data);
        if (code != 91 || fileCb == null) return;
        Uri[] out = null;
        if (rc == RESULT_OK) {
            java.util.ArrayList<Uri> L = new java.util.ArrayList<>();
            if (data != null && data.getClipData() != null) { for (int i = 0; i < data.getClipData().getItemCount(); i++) L.add(data.getClipData().getItemAt(i).getUri()); }
            else if (data != null && data.getData() != null) L.add(data.getData());
            else if (camUri != null) L.add(camUri); // צילום במצלמה – התמונה נשמרה בכתובת שהכנו
            if (!L.isEmpty()) out = L.toArray(new Uri[0]);
        }
        if (out == null && camUri != null) { try { getContentResolver().delete(camUri, null, null); } catch (Exception e) { } } // תמונה ריקה שלא צולמה
        else if (out != null && camUri != null && !java.util.Arrays.asList(out).contains(camUri)) { try { getContentResolver().delete(camUri, null, null); } catch (Exception e) { } }
        fileCb.onReceiveValue(out); fileCb = null; camUri = null;
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code == 77 && micReq != null) { // 🎙️ הקלטה בדף (מסך צילום המסך)
            if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) micReq.grant(new String[] { android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE }); else micReq.deny();
            micReq = null;
        }
        if (code == 79) { boolean g = res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED; String r = g ? MeetingRecService.begin(this) : "⚠️ בלי הרשאת מיקרופון אי אפשר להקליט"; Toast.makeText(this, "ok".equals(r) ? "🎙️ ההקלטה התחילה" : r, Toast.LENGTH_LONG).show(); }
        if (code == 78) micDone(res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED);
        if (code == 7 && geoCb != null) {
            geoCb.invoke(geoOrigin, res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED, false);
            geoCb = null;
        }
    }
}
