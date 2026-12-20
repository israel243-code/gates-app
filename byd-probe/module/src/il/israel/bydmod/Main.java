package il.israel.bydmod;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.function.Consumer;

/**
 * סקריפט 6 (20/12): למה עדכון השערים (עם הרדיו) לא מותקן במסך הרכב. קריאה בלבד – לא מתקין ולא משנה דבר.
 * בודק: הגרסה המותקנת והחתימה שלה, מקום פנוי, הורדה של שני קובצי העדכון (חתימה ישנה / חדשה) וקריאה שלהם
 * כמו שאנדרואיד קורא לפני התקנה – כולל סיבת השגיאה המדויקת (PackageParser).
 */
public class Main {
    static final String PKG = "il.israel.gates";
    static final String[][] APKS = {
        { "חתימה ישנה", "https://github.com/israel243-code/gates-app/releases/download/latest/gates.apk" },
        { "חתימה חדשה", "https://github.com/israel243-code/gates-app/releases/download/latest2/gates2.apk" },
    };

    public static String run(Context c, Consumer<String> progress) {
        StringBuilder out = new StringBuilder("סקריפט 6: למה עדכון השערים לא מותקן (קריאה בלבד)\n");
        out.append("אנדרואיד ").append(Build.VERSION.SDK_INT).append(" · ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(" · ABI ").append(String.join(",", Build.SUPPORTED_ABIS)).append('\n');
        PackageManager pm = c.getPackageManager();
        String instFp = null;
        try {
            @SuppressWarnings("deprecation") PackageInfo pi = pm.getPackageInfo(PKG, PackageManager.GET_SIGNATURES);
            instFp = fp(pi.signatures[0].toByteArray());
            out.append("מותקן: גרסה ").append(pi.versionCode).append(" · חתימה ").append(instFp, 0, 16).append(" · מתקין: ").append(pm.getInstallerPackageName(PKG)).append('\n');
        } catch (Throwable e) { out.append("מותקן: ").append(e.getClass().getSimpleName()).append('\n'); }
        for (File d : new File[] { c.getCacheDir(), Environment.getDataDirectory(), Environment.getExternalStorageDirectory() }) {
            try { StatFs s = new StatFs(d.getPath()); out.append("מקום פנוי ").append(d.getPath()).append(": ").append(s.getAvailableBytes() / 1048576).append(" MB מתוך ").append(s.getTotalBytes() / 1048576).append('\n'); }
            catch (Throwable e) { out.append("מקום ").append(d.getPath()).append(": ").append(e.getClass().getSimpleName()).append('\n'); }
        }
        int k = 0;
        for (String[] a : APKS) {
            k++;
            if (progress != null) progress.accept("מוריד ובודק קובץ " + k + " מתוך " + APKS.length);
            out.append("\n=== ").append(a[0]).append(" ===\n");
            File f = new File(c.getCacheDir(), "chk" + k + ".apk");
            try {
                HttpURLConnection h = (HttpURLConnection) new URL(a[1]).openConnection(); h.setConnectTimeout(20000); h.setReadTimeout(60000); h.setInstanceFollowRedirects(true);
                long want = h.getContentLengthLong(), got = 0;
                try (InputStream in = h.getInputStream(); FileOutputStream o = new FileOutputStream(f)) { byte[] b = new byte[65536]; int n; while ((n = in.read(b)) > 0) { o.write(b, 0, n); got += n; } }
                out.append("הורדה: ").append(got / 1024).append("KB מתוך ").append(want / 1024).append("KB").append(got == want ? " ✓" : " ✗ חלקי").append('\n');
                @SuppressWarnings("deprecation") PackageInfo p = pm.getPackageArchiveInfo(f.getPath(), PackageManager.GET_SIGNATURES);
                if (p == null) out.append("קריאה: ✗ אנדרואיד לא הצליח לקרוא את הקובץ\n");
                else {
                    String g = p.signatures != null && p.signatures.length > 0 ? fp(p.signatures[0].toByteArray()) : null;
                    out.append("קריאה: ✓ גרסה ").append(p.versionCode).append(" · minSdk ").append(p.applicationInfo != null ? p.applicationInfo.minSdkVersion : -1)
                       .append(" · חתימה ").append(g == null ? "לא נקראה" : g.substring(0, 16)).append(g != null && g.equals(instFp) ? " (= המותקנת)" : " (≠ המותקנת)").append('\n');
                }
                out.append("ניתוח מלא: ").append(parse(f)).append('\n');
            } catch (Throwable e) { out.append("שגיאה: ").append(e).append('\n'); }
            f.delete();
        }
        return out.append("\n=== סוף ===\n").toString();
    }

    /** כמו מתקין החבילות: PackageParser.parsePackage – מחזיר את סיבת הכישלון המדויקת */
    static String parse(File f) {
        try {
            Class<?> pp = Class.forName("android.content.pm.PackageParser");
            Object p = pp.getConstructor().newInstance();
            Object pkg = pp.getMethod("parsePackage", File.class, int.class).invoke(p, f, 0);
            try { pp.getMethod("collectCertificates", pkg.getClass(), boolean.class).invoke(null, pkg, false); return "✓ תקין (כולל חתימה)"; }
            catch (java.lang.reflect.InvocationTargetException e) { return "✗ חתימה: " + e.getCause(); }
            catch (Throwable e) { return "✓ תקין (חתימה לא נבדקה: " + e.getClass().getSimpleName() + ")"; }
        } catch (java.lang.reflect.InvocationTargetException e) { return "✗ " + e.getCause(); }
        catch (Throwable e) { return "לא זמין (" + e.getClass().getSimpleName() + ")"; }
    }

    static String fp(byte[] b) throws Exception {
        StringBuilder s = new StringBuilder(); for (byte x : MessageDigest.getInstance("SHA-256").digest(b)) s.append(String.format("%02X", x)); return s.toString();
    }
}
