package il.israel.gates;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Scanner;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * בדיקת עדכונים (כל עוד האפליקציה לא בחנות): הגרסה האחרונה ב-GitHub מול הגרסה המותקנת.
 * יש חדשה → חלון "להוריד?" → הורדה בדפדפן והתקנה מעל הקיימת (ההגדרות נשמרות).
 */
final class Updater {
    private Updater() {}

    static final String APK = "https://github.com/israel243-code/gates-app/releases/download/latest/gates.apk";
    private static final String API = "https://api.github.com/repos/israel243-code/gates-app/releases/tags/latest";
    // 🔐 26/11: אחרי המעבר לחתימה החדשה – העדכונים מהכתובת של הגרסאות החתומות במפתח החדש (latest2). נקבע בפתיחה (MainActivity)
    static volatile boolean NEW = false;
    static String apk() { return NEW ? "https://github.com/israel243-code/gates-app/releases/download/latest2/gates2.apk" : APK; }
    static String api() { return NEW ? "https://api.github.com/repos/israel243-code/gates-app/releases/tags/latest2" : API; }

    static int current(Context c) {
        try { return (int) c.getPackageManager().getPackageInfo(c.getPackageName(), 0).getLongVersionCode(); }
        catch (Exception e) { return 0; }
    }

    /** עד ההשקה הרשמית: "1 (עדכון N)" */
    /** הספירה למשתמש התחילה מחדש ב-18/11: עדכון 1 = בנייה 12. המספר הפנימי (versionCode) ממשיך לעלות – אנדרואיד לא מתקין מספר נמוך יותר */
    static final int BASE = 11;
    static String currentName(Context c) { return "1 (עדכון " + Math.max(1, current(c) - BASE) + ")"; }

    /**
     * הורדה בתוך האפליקציה (DownloadManager) ופתיחת מסך ההתקנה של אנדרואיד – בלי דפדפן (17/11: העדכון דרך הדפדפן לא עבד טוב).
     * בפעם הראשונה אנדרואיד מבקש לאשר "התקנה ממקור זה" לאפליקציה – פותחים את המסך הזה ומבקשים ללחוץ שוב.
     */
    static void install(Activity a) {
        if (Build.VERSION.SDK_INT >= 26 && !a.getPackageManager().canRequestPackageInstalls()) {
            Ui.dialog(a).setTitle("אישור חד-פעמי")
                    .setMessage("כדי שהאפליקציה תוכל לעדכן את עצמה, אנדרואיד מבקש לאשר \"התקנה ממקור זה\".\nבמסך שנפתח – מדליקים את המתג, חוזרים, ולוחצים שוב \"בדוק עדכונים\".")
                    .setPositiveButton("פתח", (d, w) -> a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.getPackageName()))))
                    .setNegativeButton("ביטול", null).show();
            return;
        }
        // 20/12: הורדה ישירה בתוך האפליקציה (לא DownloadManager): ברכב הרשת הרגילה בלי אינטרנט והאפליקציה עוברת לסים,
        // אבל שירות ההורדות של אנדרואיד לא – ההורדה נכשלה והרכב נתקע בגרסה 118 מ-13/12. עכשיו: הורדה, בדיקת חתימה וגרסה, התקנה.
        if (busy) { Toast.makeText(a, "⬇️ ההורדה כבר רצה" + (pct > 0 ? " (" + pct + "%)" : "") + "…", Toast.LENGTH_LONG).show(); return; }
        busy = true; pct = 0;
        Toast.makeText(a, "⬇️ מוריד את העדכון…", Toast.LENGTH_LONG).show();
        final Context app = a.getApplicationContext();
        final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
        new Thread(() -> {
            String err = null;
            try {
                java.io.File f = new java.io.File(app.getCacheDir(), "upd.apk");
                long got = download(app, f, ui);
                android.content.pm.PackageManager pm = app.getPackageManager();
                @SuppressWarnings("deprecation") android.content.pm.PackageInfo p = pm.getPackageArchiveInfo(f.getPath(), android.content.pm.PackageManager.GET_SIGNATURES);
                @SuppressWarnings("deprecation") android.content.pm.PackageInfo me = pm.getPackageInfo(app.getPackageName(), android.content.pm.PackageManager.GET_SIGNATURES);
                if (p == null || p.signatures == null || p.signatures.length == 0) throw new Exception("הקובץ שהורד לא תקין");
                if (!p.signatures[0].equals(me.signatures[0])) throw new Exception("החתימה של העדכון לא מתאימה להתקנה הזו");
                if (p.getLongVersionCode() <= current(app)) throw new Exception("כבר מעודכן");
                LocalEngine.log("⬇️ עדכון " + p.getLongVersionCode() + " הורד (" + got / 1024 + "KB) – מתקין");
                final android.net.Uri u = android.net.Uri.fromFile(f);
                ui.post(() -> { if (!SilentInstall.start(app, u)) Toast.makeText(app, "ההתקנה לא התחילה. נסה שוב.", Toast.LENGTH_LONG).show(); });
            } catch (Exception e) { err = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(); }
            busy = false;
            if (err != null) { final String m = err; LocalEngine.log("⚠️ עדכון: " + m); ui.post(() -> Toast.makeText(app, "⚠️ " + m, Toast.LENGTH_LONG).show()); }
        }).start();
    }

    private static volatile boolean busy = false;
    private static volatile int pct = 0;

    /** 22/12 (הבעלים: ההורדה ברכב נתקעת): קליטה חלשה = ממשיכים מאותה נקודה (Range) במקום להתחיל מחדש. מוותרים אחרי 12 ניסיונות רצופים בלי
     *  התקדמות, והחלק שירד נשמר ללחיצה הבאה. אם יצאה בינתיים גרסה חדשה (ETag אחר) – מתחילים מההתחלה; השרת מתעלם מ-If-Range, לכן בודקים כאן. */
    private static long download(Context app, java.io.File f, android.os.Handler ui) throws Exception {
        android.content.SharedPreferences sp = app.getSharedPreferences("gates", Context.MODE_PRIVATE);
        java.io.File part = new java.io.File(app.getCacheDir(), "upd.part");
        String last = "";
        long shown = System.currentTimeMillis();
        for (int bad = 0; bad < 12; ) {
            String tag = sp.getString("updEtag", "");
            if (tag.isEmpty()) part.delete();
            long at = part.length(), got = at;
            HttpURLConnection h = null;
            try {
                h = (HttpURLConnection) new URL(apk()).openConnection();
                h.setConnectTimeout(15000); h.setReadTimeout(20000); h.setInstanceFollowRedirects(true); h.setRequestProperty("User-Agent", "GatesApp");
                h.setRequestProperty("Accept-Encoding", "identity");
                if (at > 0) { h.setRequestProperty("Range", "bytes=" + at + "-"); }
                int code = h.getResponseCode();
                if (code == 416) { part.delete(); throw new Exception("החלק השמור לא תקין"); }
                if (code != 200 && code != 206) throw new Exception("השרת ענה " + code);
                if (code == 206 && !tag.equals(h.getHeaderField("ETag"))) { sp.edit().remove("updEtag").commit(); throw new Exception("יצאה גרסה חדשה – מתחיל מההתחלה"); }
                if (code == 200) { at = got = 0; String et = h.getHeaderField("ETag"); sp.edit().putString("updEtag", et == null ? "" : et).commit(); }
                long len = h.getContentLengthLong(), want = len > 0 ? at + len : 0;
                try (InputStream in = h.getInputStream(); java.io.FileOutputStream o = new java.io.FileOutputStream(part, code == 206)) {
                    byte[] b = new byte[65536]; int n;
                    while ((n = in.read(b)) > 0) {
                        o.write(b, 0, n); got += n; bad = 0;
                        if (want > 0) pct = (int) (got * 100 / want);
                        if (System.currentTimeMillis() - shown > 8000) { shown = System.currentTimeMillis(); final int p = pct; ui.post(() -> Toast.makeText(app, "⬇️ מוריד את העדכון: " + p + "%", Toast.LENGTH_SHORT).show()); }
                    }
                }
                if (want > 0 && got < want) throw new Exception("החיבור נקטע");
                sp.edit().remove("updEtag").commit();
                f.delete();
                if (!part.renameTo(f)) throw new Exception("אין אפשרות לשמור את הקובץ");
                return got;
            } catch (Exception e) {
                String w = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : " " + e.getMessage());
                if (!w.equals(last)) LocalEngine.log("⬇️ העדכון נעצר אחרי " + got / 1024 + "KB (" + w + ") – ממשיך לנסות");
                last = w; bad++;
            } finally { if (h != null) h.disconnect(); }
            Thread.sleep(4000);
        }
        throw new Exception("הקליטה חלשה מדי. מה שירד נשמר – לחיצה נוספת תמשיך מאותה נקודה");
    }

    /** 🔔 לפעמון בדשבורד (מצב מנהל, 18/11): בדיקה שקטה ברקע; known = מספר הבנייה האחרונה שנמצאה (0 = לא ידוע) */
    static volatile int known = 0;
    static void peek() {
        new Thread(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(api()).openConnection();
                c.setConnectTimeout(8000); c.setReadTimeout(8000); c.setRequestProperty("User-Agent", "GatesApp");
                try (InputStream in = c.getInputStream(); Scanner s = new Scanner(in, "UTF-8").useDelimiter("\\A")) {
                    String name = new JSONObject(s.hasNext() ? s.next() : "{}").optString("name", "");
                    Matcher m = Pattern.compile("b1\\.(\\d+)").matcher(name);
                    if (m.find()) known = Integer.parseInt(m.group(1));
                }
            } catch (Exception e) { /* בלי רשת – ננסה בפעם הבאה */ }
        }).start();
    }

    /** silent = בדיקה אוטומטית (פעם ביום, בפתיחה): מציג חלון רק כשיש עדכון */
    static void check(Activity a, boolean silent) {
        if (silent) {
            long last = a.getSharedPreferences("gates", Context.MODE_PRIVATE).getLong("updCheck", 0);
            if (System.currentTimeMillis() - last < 20 * 3600 * 1000L) return;
        }
        a.getSharedPreferences("gates", Context.MODE_PRIVATE).edit().putLong("updCheck", System.currentTimeMillis()).apply();
        if (!silent) Toast.makeText(a, "בודק עדכונים…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            int latest = 0;
            String notes = "";
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(api()).openConnection();
                c.setConnectTimeout(15000);
                c.setReadTimeout(15000);
                c.setRequestProperty("Accept", "application/vnd.github+json");
                c.setRequestProperty("User-Agent", "GatesApp");
                try (InputStream in = c.getInputStream(); Scanner s = new Scanner(in, "UTF-8").useDelimiter("\\A")) {
                    JSONObject j = new JSONObject(s.hasNext() ? s.next() : "{}");
                    String name = j.optString("name", "");
                    Matcher m = Pattern.compile("b1\\.(\\d+)").matcher(name); // המספר הפנימי; "עדכון #N" רק לתצוגה
                    if (!m.find()) { m = Pattern.compile("עדכון (\\d+)").matcher(name); if (!m.find()) m = null; }
                    if (m != null) latest = Integer.parseInt(m.group(1));
                    notes = j.optString("body", "");
                }
            } catch (Exception e) {
                LocalEngine.log("⚠️ בדיקת עדכון נכשלה: " + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : " " + e.getMessage()));
                if (!silent) a.runOnUiThread(() -> Toast.makeText(a, "לא הצלחתי לבדוק עכשיו. נסה שוב בעוד רגע.", Toast.LENGTH_LONG).show());
                return;
            }
            final int lv = latest;
            final String nt = notes;
            a.runOnUiThread(() -> {
                if (a.isFinishing()) return;
                if (lv > current(a)) {
                    Ui.dialog(a)
                            .setTitle("🆕 יש עדכון חדש לאפליקציה")
                            .setMessage("הגרסה שלך: " + currentName(a) + " · העדכון החדש: עדכון " + Math.max(1, lv - BASE) + "\n" + (nt.isEmpty() || nt.equals("בנייה אוטומטית") ? "" : nt + "\n")
                                    + "\nההורדה נעשית בתוך האפליקציה, ובסוף נפתח מסך ההתקנה – לוחצים \"עדכן\". ההגדרות שלך נשמרות.")
                            .setPositiveButton("⬇️ עדכן עכשיו", (d, w) -> install(a))
                            .setNegativeButton("אחר כך", null)
                            .show();
                } else if (!silent) {
                    Toast.makeText(a, "✅ יש לך את הגרסה האחרונה (" + currentName(a) + ")", Toast.LENGTH_LONG).show();
                }
            });
        }).start();
    }

    /** 🆕 15/12 (הבעלים: "עדכונים ישירים מתוך האפליקציה, לא רק הודעות בוואטסאפ"): נקרא מ-NoteJob ברקע (כל ~15 דק׳) –
     *  גרסה חדשה ב-GitHub = התראה אחת בטלפון "יש עדכון", לחיצה = הורדה והתקנה בתוך האפליקציה. */
    static void notifyIfNew(Context c) {
        android.content.SharedPreferences sp = c.getSharedPreferences("gates", Context.MODE_PRIVATE);
        if (System.currentTimeMillis() - sp.getLong("updBg", 0) < 25 * 60 * 1000L) return; // GitHub: לא יותר מפעמיים בשעה
        sp.edit().putLong("updBg", System.currentTimeMillis()).apply();
        NEW = Migrate.onNewKey(c);
        int lv = 0;
        try {
            HttpURLConnection h = (HttpURLConnection) new URL(api()).openConnection();
            h.setConnectTimeout(10000); h.setReadTimeout(10000); h.setRequestProperty("User-Agent", "GatesApp");
            try (InputStream in = h.getInputStream(); Scanner s = new Scanner(in, "UTF-8").useDelimiter("\\A")) {
                Matcher m = Pattern.compile("b1\\.(\\d+)").matcher(new JSONObject(s.hasNext() ? s.next() : "{}").optString("name", ""));
                if (m.find()) lv = Integer.parseInt(m.group(1));
            }
        } catch (Exception e) { return; }
        known = lv;
        if (lv <= current(c) || lv <= sp.getInt("updNoted", 0)) return;
        sp.edit().putInt("updNoted", lv).apply();
        android.app.NotificationManager nm = c.getSystemService(android.app.NotificationManager.class);
        if (nm == null) return;
        nm.createNotificationChannel(new android.app.NotificationChannel("app_updates", "עדכוני האפליקציה", android.app.NotificationManager.IMPORTANCE_HIGH));
        Intent i = new Intent(c, MainActivity.class).putExtra("doUpdate", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        android.app.PendingIntent pi = android.app.PendingIntent.getActivity(c, 7390, i, android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT);
        android.app.Notification n = new android.app.Notification.Builder(c, "app_updates").setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("🆕 יש עדכון לאפליקציה").setContentText("עדכון " + Math.max(1, lv - BASE) + " מוכן. לחץ כדי לעדכן עכשיו.")
            .setContentIntent(pi).setAutoCancel(true).build();
        try { nm.notify(7390, n); } catch (SecurityException e) { /* אין הרשאת התראות */ }
    }
}
