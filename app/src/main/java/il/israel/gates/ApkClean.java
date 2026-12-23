package il.israel.gates;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 🧹 23/12 (הבעלים: "קבצי התקנה בפלאפון"; בחר "לשאול אותי לפני מחיקה"): קבצי התקנה שנשארו בהורדות ובמסמכי וואטסאפ.
 *  רק במצב מנהל, ורק אחרי אישור "גישה לכל הקבצים". הבדיקה ברקע (NoteJob) רק מתריעה; נמחק רק אחרי "מחק" בחלון. */
final class ApkClean {
    private ApkClean() {}
    private static final String CH = "apk_clean";
    static final int NOTE = 7395;

    private static SharedPreferences sp(Context c) { return c.getSharedPreferences("gates", Context.MODE_PRIVATE); }
    static boolean relevant(Context c) { return Build.VERSION.SDK_INT >= 30 && !Prefs.carScreen(c) && Prefs.isDash(Prefs.admin(c)); }
    static boolean allowed(Context c) { return relevant(c) && Environment.isExternalStorageManager(); }

    static List<File> find() {
        List<File> out = new ArrayList<>();
        File root = Environment.getExternalStorageDirectory();
        walk(new File(root, "Download"), 0, out);
        walk(new File(root, "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Documents"), 0, out);
        walk(new File(root, "Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Documents"), 0, out);
        return out;
    }

    private static void walk(File d, int depth, List<File> out) {
        File[] l = d.listFiles();
        if (l == null) return;
        for (File f : l) {
            if (f.isDirectory()) { if (depth < 4) walk(f, depth + 1, out); }
            // שעה מאז השינוי האחרון – לא לגעת בקובץ שעוד יורד או מותקן עכשיו
            else if (f.getName().toLowerCase().matches(".*\\.(apk|apks|xapk|apkm)") && System.currentTimeMillis() - f.lastModified() > 3600 * 1000L) out.add(f);
        }
    }

    private static Set<String> paths(List<File> l) { Set<String> s = new HashSet<>(); for (File f : l) s.add(f.getPath()); return s; }
    static void seen(Context c, List<File> l) { sp(c).edit().putStringSet("apkSeen", paths(l)).apply(); }

    static String size(long b) { return b >= 1048576 ? b / 1048576 + " מגה" : Math.max(1, b / 1024) + " קילו"; }
    static long total(List<File> l) { long n = 0; for (File f : l) n += f.length(); return n; }

    /** ברקע: התראה אחת כשנמצאו קבצים שעוד לא נשאלת עליהם. לא בלילה */
    static void notifyIfNeeded(Context c) {
        File own = new File(c.getCacheDir(), "upd.apk"); // קובץ העדכון של האפליקציה עצמה
        if (own.exists() && System.currentTimeMillis() - own.lastModified() > 24 * 3600 * 1000L) own.delete();
        if (!allowed(c)) return;
        int hr = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        if (hr < 8 || hr >= 22) return;
        List<File> l = find();
        if (l.isEmpty() || sp(c).getStringSet("apkSeen", new HashSet<>()).containsAll(paths(l))) return;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        nm.createNotificationChannel(new NotificationChannel(CH, "ניקוי קבצי התקנה", NotificationManager.IMPORTANCE_DEFAULT));
        PendingIntent pi = PendingIntent.getActivity(c, NOTE, new Intent(c, ApkCleanActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(c, CH).setSmallIcon(R.drawable.ic_stat).setContentTitle("🧹 למחוק קבצי התקנה?")
            .setContentText((l.size() == 1 ? "קובץ אחד" : l.size() + " קבצים") + ", " + size(total(l)) + ". לחץ כדי לראות ולמחוק.")
            .setContentIntent(pi).setAutoCancel(true).build();
        try { nm.notify(NOTE, n); seen(c, l); } catch (SecurityException e) { /* אין הרשאת התראות */ }
    }

    static void ask(Activity a, Runnable done) {
        if (!allowed(a)) {
            Ui.dialog(a).setTitle("אישור חד-פעמי")
                .setMessage("כדי למצוא ולמחוק קבצי התקנה, אנדרואיד מבקש לאשר \"גישה לכל הקבצים\".\nבמסך שנפתח מדליקים את המתג וחוזרים לכאן. שום קובץ לא נמחק בלי שתלחץ \"מחק\".")
                .setPositiveButton("פתח", (d, w) -> {
                    try { a.startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + a.getPackageName()))); }
                    catch (Exception e) { try { a.startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)); } catch (Exception e2) { Toast.makeText(a, "המסך הזה לא קיים בטלפון", Toast.LENGTH_LONG).show(); } } })
                .setNegativeButton("ביטול", null).setOnDismissListener(d -> done.run()).show();
            return;
        }
        final Context app = a.getApplicationContext();
        new Thread(() -> {
            final List<File> l = find();
            a.runOnUiThread(() -> {
                if (a.isFinishing()) return;
                if (l.isEmpty()) { Toast.makeText(app, "✅ אין קבצי התקנה למחיקה", Toast.LENGTH_LONG).show(); done.run(); return; }
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < Math.min(20, l.size()); i++) sb.append("• ").append(l.get(i).getName()).append(" (").append(size(l.get(i).length())).append(")\n");
                if (l.size() > 20) sb.append("ועוד ").append(l.size() - 20).append(" קבצים\n");
                Ui.dialog(a).setTitle("🧹 למחוק " + (l.size() == 1 ? "קובץ אחד" : l.size() + " קבצים") + "? (" + size(total(l)) + ")")
                    .setMessage(sb + "\nהאפליקציות שכבר מותקנות לא נפגעות. המחיקה היא לתמיד.")
                    .setPositiveButton("מחק", (d, w) -> new Thread(() -> {
                        int ok = 0; long mb = 0; List<String> gone = new ArrayList<>();
                        for (File f : l) { long s = f.length(); if (f.delete()) { ok++; mb += s; gone.add(f.getPath()); } }
                        if (!gone.isEmpty()) MediaScannerConnection.scanFile(app, gone.toArray(new String[0]), null, null);
                        final String m = ok == l.size() ? "✅ נמחקו " + ok + " קבצים, התפנו " + size(mb) : "⚠️ נמחקו " + ok + " מתוך " + l.size() + " קבצים";
                        LocalEngine.log("🧹 קבצי התקנה: " + m);
                        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> Toast.makeText(app, m, Toast.LENGTH_LONG).show());
                    }).start())
                    .setNegativeButton("השאר", (d, w) -> seen(app, l)).setOnDismissListener(d -> done.run()).show();
            });
        }).start();
    }
}
