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
        try {
            final DownloadManager dm = a.getSystemService(DownloadManager.class);
            final long id = dm.enqueue(new DownloadManager.Request(Uri.parse(apk()))
                    .setTitle("עדכון לאפליקציית השערים").setMimeType("application/vnd.android.package-archive")
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                    .setDestinationInExternalFilesDir(a, Environment.DIRECTORY_DOWNLOADS, "gates-" + System.currentTimeMillis() + ".apk"));
            Toast.makeText(a, "⬇️ מוריד את העדכון…", Toast.LENGTH_LONG).show();
            final Context app = a.getApplicationContext();
            BroadcastReceiver done = new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent i) {
                    if (i.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1) != id) return;
                    try { app.unregisterReceiver(this); } catch (Exception e) { /* כבר בוטל */ }
                    Uri u = dm.getUriForDownloadedFile(id);
                    if (u == null) { Toast.makeText(app, "ההורדה נכשלה. נסה שוב.", Toast.LENGTH_LONG).show(); return; }
                    if (!SilentInstall.start(app, u)) SilentInstall.open(app, u); // 19/11: קודם מתקין רשום (עדכון בלי אישור), ואם לא – הדרך הישנה
                }
            };
            IntentFilter f = new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(done, f, Context.RECEIVER_EXPORTED); else app.registerReceiver(done, f);
        } catch (Exception e) {
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(apk()))); // גיבוי: דרך הדפדפן
        }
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
                c.setConnectTimeout(8000);
                c.setReadTimeout(8000);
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
