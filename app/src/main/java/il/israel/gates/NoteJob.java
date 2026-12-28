package il.israel.gates;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.webkit.CookieManager;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import org.json.JSONObject;

/** 🔔 14/12 (הבעלים: "התראות באפליקציה עצמה – לוחץ ומגיע ישר לשולחן העגול"): בלי שירות התראות חיצוני –
 *  האפליקציה בודקת בשרת כל ~15 דק׳ (task?a=appnote, רק במצב מנהל), והתראה חדשה מוצגת; לחיצה פותחת את הדשבורד במקום הנכון (‎#round). */
public class NoteJob extends JobService {
    private static final int JOB_ID = 7301;
    private static final String CH = "assistant_notes";

    static void schedule(Context c) { // 15/12: לכולם – גם בדיקת עדכונים לאפליקציה (Updater.notifyIfNew); התראות העוזר רק במצב מנהל
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js == null || js.getPendingJob(JOB_ID) != null) return;
        JobInfo.Builder b = new JobInfo.Builder(JOB_ID, new ComponentName(c, NoteJob.class))
            .setPeriodic(15 * 60 * 1000L).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true);
        try { js.schedule(b.build()); } catch (Exception e) { /* בלי */ }
    }

    @Override
    public boolean onStartJob(JobParameters p) {
        final Context c = getApplicationContext();
        new Thread(() -> { try { check(c); } catch (Exception e) { /* בפעם הבאה */ } jobFinished(p, false); }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters p) { return true; }

    static void check(Context c) throws Exception {
        try { Updater.notifyIfNew(c); } catch (Exception e) { /* בפעם הבאה */ }
        try { MeetingRecService.sendPending(c); } catch (Exception e) { /* 🎙️ 15/12: הקלטות פגישה שלא נשלחו */ }
        try { ApkClean.notifyIfNeeded(c); } catch (Exception e) { /* 🧹 23/12: קבצי התקנה */ }
        String admin = Prefs.admin(c);
        if (!Prefs.isDash(admin)) return;
        try { Widgets.fetch(c); } catch (Exception e) { /* 📲 28/12: ווידג'טים – בפעם הבאה */ }
        String base = admin.split("#")[0].replaceAll("/+$", "");
        HttpURLConnection h = (HttpURLConnection) new URL(base + "/task?a=appnote").openConnection();
        h.setConnectTimeout(15000); h.setReadTimeout(15000);
        String ck = CookieManager.getInstance().getCookie(base + "/");
        if (ck != null) h.setRequestProperty("Cookie", ck);
        h.setRequestProperty("User-Agent", "GatesApp NoteJob");
        if (h.getResponseCode() != 200) return;
        StringBuilder sb = new StringBuilder();
        try (InputStream in = h.getInputStream()) { byte[] buf = new byte[4096]; int n; while ((n = in.read(buf)) > 0) sb.append(new String(buf, 0, n, "UTF-8")); }
        JSONObject n = new JSONObject(sb.toString()).optJSONObject("n");
        if (n == null) return;
        long id = n.optLong("id");
        android.content.SharedPreferences sp = c.getSharedPreferences("gates", MODE_PRIVATE);
        if (id <= sp.getLong("noteLast", 0)) return;
        sp.edit().putLong("noteLast", id).apply();
        post(c, n.optString("title"), n.optString("text"), n.optString("hash"), (int) (id % 100000));
    }

    private static void post(Context c, String title, String text, String hash, int id) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        nm.createNotificationChannel(new NotificationChannel(CH, "התראות מהעוזר", NotificationManager.IMPORTANCE_HIGH));
        Intent i = new Intent(c, MainActivity.class).putExtra("openHash", hash).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(c, 7300 + id % 50, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(c, CH).setContentTitle(title).setSmallIcon(R.drawable.ic_stat)
            .setContentIntent(pi).setAutoCancel(true).setWhen(System.currentTimeMillis()).setShowWhen(true).setTimeoutAfter(3 * 3600 * 1000L);
        if (text != null && !text.isEmpty()) b.setContentText(text).setStyle(new Notification.BigTextStyle().bigText(text));
        try { nm.notify(7300 + id % 50, b.build()); } catch (SecurityException e) { /* אין הרשאת התראות */ }
    }
}
