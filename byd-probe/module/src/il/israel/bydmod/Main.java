package il.israel.bydmod;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.function.Consumer;

/**
 * סקריפט 8 (27/12): אפליקציית השערים במסך הרכב לא מגיבה. התקנה מחדש (גם של אותה גרסה) סוגרת אותה ומפעילה מחדש,
 * ההגדרות נשמרות. מדווח גם את גרסת הדפדפן הפנימי (WebView) של הרכב.
 */
public class Main {
    static final String PKG = "il.israel.gates";
    static final String[] URLS = {
        "https://github.com/israel243-code/gates-app/releases/download/latest2/gates2.apk",
        "https://github.com/israel243-code/gates-app/releases/download/latest/gates.apk",
    };
    static final String ACT = "il.israel.bydmod.GATES_INSTALL";

    public static String run(Context c, Consumer<String> progress) {
        StringBuilder out = new StringBuilder("סקריפט 8: התקנה מחדש של השערים ברכב\n");
        PackageManager pm = c.getPackageManager();
        String inst; long instVer;
        try { PackageInfo w = android.webkit.WebView.getCurrentWebViewPackage(); out.append("דפדפן ברכב: ").append(w == null ? "לא ידוע" : w.packageName + " " + w.versionName).append('\n'); } catch (Throwable e) { out.append("דפדפן ברכב: לא ידוע\n"); }
        try {
            @SuppressWarnings("deprecation") PackageInfo pi = pm.getPackageInfo(PKG, PackageManager.GET_SIGNATURES);
            inst = fp(pi.signatures[0].toByteArray()); instVer = pi.versionCode;
            out.append("מותקן: גרסה ").append(instVer).append('\n');
        } catch (Throwable e) { return out.append("שערים לא מותקנת: ").append(e).toString(); }

        File f = new File(c.getCacheDir(), "gates-upd.apk"); long ver = 0; boolean ok = false;
        for (String u : URLS) {
            if (progress != null) progress.accept("מוריד את העדכון…");
            try {
                HttpURLConnection h = (HttpURLConnection) new URL(u).openConnection(); h.setConnectTimeout(20000); h.setReadTimeout(60000); h.setInstanceFollowRedirects(true);
                long want = h.getContentLengthLong(), got = 0;
                try (InputStream in = h.getInputStream(); FileOutputStream o = new FileOutputStream(f)) { byte[] b = new byte[65536]; int n; while ((n = in.read(b)) > 0) { o.write(b, 0, n); got += n; } }
                if (want > 0 && got != want) { out.append("הורדה חלקית\n"); continue; }
                @SuppressWarnings("deprecation") PackageInfo p = pm.getPackageArchiveInfo(f.getPath(), PackageManager.GET_SIGNATURES);
                if (p == null || p.signatures == null || p.signatures.length == 0) { out.append("הקובץ לא נקרא\n"); continue; }
                if (!inst.equals(fp(p.signatures[0].toByteArray()))) continue; // חתימה אחרת – הקובץ השני
                ver = p.versionCode; ok = true; break;
            } catch (Throwable e) { out.append("הורדה: ").append(e.getClass().getSimpleName()).append('\n'); }
        }
        if (!ok) return out.append("✗ לא נמצא קובץ עדכון בחתימה של הגרסה המותקנת\n").toString();
        out.append("הורד: גרסה ").append(ver).append(" (").append(f.length() / 1024).append("KB), החתימה מתאימה ✓\n");
        if (ver < instVer) return out.append("הקובץ ישן מהמותקן – לא מתקין\n").toString();

        final String[] res = { null };
        final Object lock = new Object();
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override public void onReceive(Context x, Intent i) {
                int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
                if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    Intent conf = i.getParcelableExtra(Intent.EXTRA_INTENT);
                    if (conf != null) { conf.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); x.startActivity(conf); }
                    if (progress != null) progress.accept("לחץ \"התקן\" / \"עדכן\" במסך שנפתח");
                    return;
                }
                synchronized (lock) { res[0] = (st == PackageInstaller.STATUS_SUCCESS ? "✅ העדכון הותקן" : "✗ ההתקנה נכשלה (" + st + "): " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)); lock.notifyAll(); }
            }
        };
        try {
            c.getApplicationContext().registerReceiver(r, new IntentFilter(ACT));
            PackageInstaller pi = pm.getPackageInstaller();
            PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            sp.setAppPackageName(PKG);
            int sid = pi.createSession(sp);
            try (PackageInstaller.Session s = pi.openSession(sid)) {
                try (InputStream in = new FileInputStream(f); OutputStream o = s.openWrite("gates.apk", 0, f.length())) { byte[] b = new byte[65536]; int n; while ((n = in.read(b)) > 0) o.write(b, 0, n); s.fsync(o); }
                PendingIntent pend = PendingIntent.getBroadcast(c, sid, new Intent(ACT).setPackage(c.getPackageName()), PendingIntent.FLAG_UPDATE_CURRENT | 0x02000000 /* FLAG_MUTABLE */);
                s.commit(pend.getIntentSender());
            }
            if (progress != null) progress.accept("פותח את מסך ההתקנה…");
            synchronized (lock) { long end = System.currentTimeMillis() + 180000; while (res[0] == null && System.currentTimeMillis() < end) lock.wait(2000); }
            out.append(res[0] != null ? res[0] : "⏳ לא התקבלה תשובה תוך 3 דק׳ (אולי המסך עוד פתוח)").append('\n');
        } catch (Throwable e) { out.append("✗ ").append(e).append('\n'); }
        try { c.getApplicationContext().unregisterReceiver(r); } catch (Throwable e) { /* כבר */ }
        f.delete();
        return out.append("=== סוף ===\n").toString();
    }

    static String fp(byte[] b) throws Exception {
        StringBuilder s = new StringBuilder(); for (byte x : MessageDigest.getInstance("SHA-256").digest(b)) s.append(String.format("%02X", x)); return s.toString();
    }
}
