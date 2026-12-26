package il.israel.gates;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.Locale;

// 🎙️ הקלטת פגישה (15/12, הבעלים: "להקליט ברקע ולצאת מהאפליקציה"). שירות חזית עם התראה קבועה (שעון, ⏸ / ⏹),
// ממשיך גם כשהמסך כבוי או כשיוצאים מהאפליקציה. ההקלטה נשמרת בקטעים של ~10 דק׳ (setNextOutputFile – בלי הפסקה בהקלטה),
// וכל קטע שנסגר נשלח לשרת מיד (/gcfg?mtg=1) – כך גם אם הטלפון נכבה באמצע, מה שהוקלט עד אז לא הולך לאיבוד.
// בלי רשת – הקטעים מחכים בתיקייה meetrec ונשלחים בפעם הבאה (פתיחת האפליקציה / בדיקת העדכונים כל ~30 דק׳).
// ⏯️ 22/12 (הבעלים: "להשהות, וכשממשיך מהמחשב הוא יודע שזה ממשיך"): השהיה סוגרת את הקטע ושולחת אותו (בלי סיכום), והמשך – כאן או בכל מכשיר –
// הוא הקלטה חדשה (id) ששייכת לאותה פגישה (root). סוג הקטע בשם הקובץ: 0 = אמצע, 1 = סיום, 3 = השהיה; קובץ _zzz_ = סימון בלבד (סיום / השהיה בלי קול).
public class MeetingRecService extends Service {
    static final String CH = "meeting_rec";
    static final long PART_BYTES = 2_400_000L; // ~10 דק׳ ב-32kbps
    static volatile boolean on = false, paused = false;
    static volatile String msg = "", id = "", root = "", prevId = "", liveId = ""; // prevId = הקטע הקודם של אותה פגישה (לסיום כשהקטע הנוכחי ריק)
    static volatile long base = 0; // האורך הכולל כשהתחיל הקטע הנוכחי
    static volatile long start = 0, pausedMs = 0, pauseAt = 0;
    static volatile int part = 0;
    private MediaRecorder mr;
    private File cur;
    private PowerManager.WakeLock wl;
    private final Handler h = new Handler(Looper.getMainLooper());
    private int ticks = 0;
    private final Runnable tick = new Runnable() { public void run() { if (on) { update(); if (++ticks % 2 == 0) live(); h.postDelayed(this, 30000); } } };

    static long dur() { long now = paused ? pauseAt : System.currentTimeMillis(); return start == 0 ? 0 : Math.max(0, (now - start - pausedMs) / 1000); }

    /** "ok" / "perm" (צריך הרשאת מיקרופון) / הודעת שגיאה */
    static String begin(Context c) { return begin(c, ""); }
    /** cont = מזהה פגישה שממשיכים אותה (גם אם התחילה במכשיר אחר), או "" */
    static String begin(Context c, String cont) {
        if (on) return "ok";
        if (c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return "perm";
        msg = "";
        Intent i = new Intent(c, MeetingRecService.class).putExtra("cont", cont != null && cont.matches("[a-z0-9]{6,24}") ? cont : "");
        try { if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i); } catch (Exception e) { return "⚠️ ההקלטה לא התחילה: " + e.getMessage(); }
        return "ok";
    }
    static void finish(Context c) { if (on) c.startService(new Intent(c, MeetingRecService.class).setAction("stop")); }
    static void togglePause(Context c) { if (on) c.startService(new Intent(c, MeetingRecService.class).setAction("pause")); }
    /** 🔒 26/12: "recLock" כבוי = ההתראה של ההקלטה לא מופיעה במסך הנעילה (לבחירת המשתמש בהגדרות) */
    static void refresh(Context c) { if (on) c.startService(new Intent(c, MeetingRecService.class).setAction("refresh")); }
    static String state(Context c) {
        return "{\"on\":" + on + ",\"paused\":" + paused + ",\"dur\":" + dur() + ",\"pending\":" + pendingCount(c) + ",\"msg\":\"" + msg.replace("\\", "").replace("\"", "'") + "\"}";
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent i, int flags, int sid) {
        if (i == null) { stopSelf(); return START_NOT_STICKY; }
        if ("pause".equals(i.getAction())) { doPause(); return START_NOT_STICKY; }
        if ("refresh".equals(i.getAction())) { if (on) update(); else stopSelf(); return START_NOT_STICKY; }
        if ("stop".equals(i.getAction())) { if (on) stopSelf(); return START_NOT_STICKY; }
        if (on) return START_NOT_STICKY;
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CH, "הקלטת פגישה", NotificationManager.IMPORTANCE_DEFAULT);
            ch.setSound(null, null); ch.enableVibration(false); ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC); ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        id = newId(); String ct = i.getStringExtra("cont"); root = ct == null || ct.isEmpty() ? id : ct; prevId = root; liveId = ""; base = 0;
        part = 0; start = System.currentTimeMillis(); pausedMs = 0; paused = false; on = true;
        try {
            if (Build.VERSION.SDK_INT >= 30) startForeground(9, notif(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE); else startForeground(9, notif());
        } catch (Exception e) { on = false; msg = "⚠️ אין הרשאה להקליט ברקע – לאשר מיקרופון בהגדרות האפליקציה"; stopSelf(); return START_NOT_STICKY; }
        try {
            openRec();
        } catch (Exception e) {
            LocalEngine.log("🎙️ ההקלטה לא התחילה: " + e.getMessage());
            msg = "⚠️ ההקלטה לא התחילה (המיקרופון תפוס?)"; releaseRec(); on = false; stopSelf(); return START_NOT_STICKY;
        }
        try { PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE); wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "gates:meeting"); wl.acquire(8 * 3600 * 1000L); } catch (Exception e) { /* בלי */ }
        LocalEngine.log("🎙️ הקלטת פגישה התחילה");
        h.postDelayed(tick, 30000); live();
        return START_NOT_STICKY;
    }

    private static String newId() { return Long.toString(System.currentTimeMillis(), 36) + Integer.toString((int) (Math.random() * 1679616), 36); }
    private void openRec() throws Exception {
            mr = new MediaRecorder();
            mr.setAudioSource(MediaRecorder.AudioSource.MIC);
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            mr.setAudioChannels(1); mr.setAudioSamplingRate(16000); mr.setAudioEncodingBitRate(32000);
            cur = partFile(0); mr.setOutputFile(cur);
            mr.setMaxFileSize(PART_BYTES);
            mr.setOnInfoListener((r, what, extra) -> {
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_APPROACHING) { // קטע חדש בלי הפסקה
                    try { File nf = partFile(part + 1); r.setNextOutputFile(nf); } catch (Exception e) { LocalEngine.log("🎙️ קטע הבא נכשל: " + e.getMessage()); }
                } else if (what == MediaRecorder.MEDIA_RECORDER_INFO_NEXT_OUTPUT_FILE_STARTED) { // הקטע הקודם נסגר – לשליחה
                    File done = cur; part++; cur = partFile(part);
                    markReady(done, 0); sendSoon();
                } else if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED) { // לא הספקנו להחליף קובץ – מתחילים מקליט חדש
                    h.post(this::restartRecorder);
                }
            });
            mr.setOnErrorListener((r, what, extra) -> { LocalEngine.log("🎙️ שגיאת מקליט " + what); h.post(this::restartRecorder); });
            mr.prepare(); mr.start();
    }

    private void doPause() {
        if (!on) return;
        if (paused) { // המשך: קטע חדש ששייך לאותה פגישה
            String old = id;
            pausedMs += System.currentTimeMillis() - pauseAt; paused = false; base = dur();
            id = newId(); part = 0; if (root.isEmpty()) { root = id; prevId = id; } else prevId = old;
            try { openRec(); }
            catch (Exception e) { LocalEngine.log("🎙️ ההמשך נכשל: " + e.getMessage()); msg = "⚠️ ההקלטה לא המשיכה (המיקרופון תפוס?) – נסה שוב"; releaseRec(); if (cur != null) cur.delete(); cur = null; if (root.equals(id)) root = ""; id = old; prevId = old; pauseAt = System.currentTimeMillis(); paused = true; }
        } else { // השהיה: מה שהוקלט נשלח ונשמר, בלי סיכום
            pauseAt = System.currentTimeMillis(); paused = true;
            File last = cur; releaseRec(); cur = null;
            if (last != null && last.length() > 2000) markReady(last, 3); else if (part > 0) mark(3); else { if (last != null) last.delete(); if (root.equals(id)) root = ""; else id = prevId; }
            sendSoon();
        }
        update(); live();
    }

    // המקליט נעצר מעצמו (שגיאה / הקובץ מלא) – סוגרים את הקטע ופותחים מקליט חדש לקטע הבא
    private void restartRecorder() {
        if (!on || paused) return;
        File done = cur; releaseRec();
        if (done != null && done.length() > 2000) markReady(done, 0);
        part++; cur = partFile(part);
        try {
            mr = new MediaRecorder();
            mr.setAudioSource(MediaRecorder.AudioSource.MIC); mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4); mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            mr.setAudioChannels(1); mr.setAudioSamplingRate(16000); mr.setAudioEncodingBitRate(32000);
            mr.setOutputFile(cur); mr.prepare(); mr.start();
        } catch (Exception e) { LocalEngine.log("🎙️ מקליט חדש נכשל: " + e.getMessage()); msg = "⚠️ ההקלטה נעצרה – נשלח מה שהוקלט"; stopSelf(); }
        sendSoon();
    }
    private void releaseRec() { try { if (mr != null) { mr.stop(); } } catch (Exception e) { /* כבר עצר */ } try { if (mr != null) mr.release(); } catch (Exception e) { /* אין */ } mr = null; }

    private void update() { try { getSystemService(NotificationManager.class).notify(9, notif()); } catch (Exception e) { /* אין */ } }
    private Notification notif() {
        boolean lockShow = Prefs.flag(this, "recLock", true);
        PendingIntent pi = PendingIntent.getActivity(this, 9, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent pp = PendingIntent.getService(this, 91, new Intent(this, MeetingRecService.class).setAction("pause"), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent ps = PendingIntent.getService(this, 92, new Intent(this, MeetingRecService.class).setAction("stop"), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CH) : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle(paused ? "⏸ הקלטת פגישה מושהית" : "🔴 מקליט פגישה")
            .setContentText(paused ? "נשמר. אפשר להמשיך כאן או במחשב" : "בסיום: תמלול וסיכום בוואטסאפ")
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(pi).setVisibility(lockShow ? Notification.VISIBILITY_PUBLIC : Notification.VISIBILITY_SECRET).setCategory(Notification.CATEGORY_STATUS);
        if (on && !paused && start > 0) b.setUsesChronometer(true).setShowWhen(true).setWhen(System.currentTimeMillis() - dur() * 1000);
        else b.setShowWhen(false);
        b.addAction(new Notification.Action.Builder(null, paused ? "▶ המשך" : "⏸ השהה", pp).build());
        b.addAction(new Notification.Action.Builder(null, "⏹ סיום ושליחה", ps).build());
        if (lockShow && Build.VERSION.SDK_INT >= 36) { // "עדכון חי" מוצג גם במסך הנעילה
            try { Notification.Builder.class.getMethod("setRequestPromotedOngoing", boolean.class).invoke(b, true); } catch (Exception e) { /* אין */ }
            try { Notification.Builder.class.getMethod("setShortCriticalText", String.class).invoke(b, "🎙️"); } catch (Exception e) { /* אין */ }
        }
        return b.build();
    }

    @Override public void onDestroy() {
        h.removeCallbacks(tick);
        if (on) {
            boolean wasP = paused;
            if (paused) { pausedMs += System.currentTimeMillis() - pauseAt; paused = false; }
            File last = cur; releaseRec();
            long s = dur();
            if (wasP) { if (!root.isEmpty()) mark(1); } // סיום מתוך השהיה – הכול כבר נשלח, רק מסמנים לשרת לסכם
            else if (last != null && last.length() > 2000) markReady(last, 1);
            else { if (last != null) last.delete(); if (part == 0) id = prevId; mark(1); } // הקטע האחרון ריק – סימון סיום בלבד
            msg = s >= 5 ? "⬆️ ההקלטה (" + (s / 60) + " דק׳) נשלחת לתמלול…" : "";
            LocalEngine.log("🎙️ הקלטת פגישה הסתיימה: " + s + " שנ׳");
        }
        on = false; start = 0; base = 0; root = "";
        File[] junk = dir(this).listFiles((d, n) -> n.endsWith(".m4a")); if (junk != null) for (File f : junk) if (f.length() < 2000) f.delete(); // קובץ הבא שהוכן ולא נוצל
        try { if (wl != null && wl.isHeld()) wl.release(); } catch (Exception e) { /* אין */ }
        sendSoon();
        super.onDestroy();
    }

    // ---- קבצים: meetrec/<id>_<n>.m4a בהקלטה; מוכן לשליחה: <id>_<n>_<dur>_<last>.up ----
    private File partFile(int n) { return new File(dir(this), id + "_" + String.format(Locale.US, "%03d", n) + ".m4a"); }
    private static File dir(Context c) { File d = new File(c.getFilesDir(), "meetrec"); d.mkdirs(); return d; }
    private String cont() { return root.isEmpty() || root.equals(id) ? "" : root; }
    private void markReady(File f, int kind) {
        if (f == null || !f.exists()) return;
        if (f.length() < 2000) { f.delete(); return; }
        String n = f.getName().replace(".m4a", "");
        f.renameTo(new File(dir(this), n + "_" + Math.max(0, dur() - base) + "_" + kind + "_" + cont() + ".up"));
    }
    private void mark(int kind) { // סימון בלי קול: 1 = סיום, 3 = השהיה (zzz – נשלח אחרי כל הקטעים של אותו מזהה)
        if (id.isEmpty()) return;
        try (java.io.FileOutputStream o = new java.io.FileOutputStream(new File(dir(this), id + "_zzz_0_" + kind + "_" + liveId + ".up"))) { o.write(1); } catch (Exception e) { LocalEngine.log("🎙️ סימון סיום נכשל: " + e.getMessage()); }
    }
    private void live() { // "מקליט עכשיו" – כדי שמכשיר אחר לא יסיים את הפגישה באמצע
        final String c = cont(), sid = id; if (c.isEmpty() || paused) return; liveId = sid; final Context app = getApplicationContext();
        new Thread(() -> { try { String b = base(app); if (b == null) return; HttpURLConnection h = (HttpURLConnection) new URL(b + "&live=1&id=" + c + "&sid=" + sid).openConnection(); h.setConnectTimeout(10000); h.setReadTimeout(10000); h.setRequestMethod("POST"); h.setDoOutput(true); h.setFixedLengthStreamingMode(0); h.getOutputStream().close(); h.getResponseCode(); h.disconnect(); } catch (Exception e) { /* לא חשוב */ } }).start();
    }
    private static String base(Context c) {
        String s = Prefs.url(c); if (!Prefs.valid(s)) return null;
        Uri u = Uri.parse(s);
        return u.getScheme() + "://" + u.getAuthority() + u.getPath().replaceAll("/+$", "") + "/gcfg?mtg=1&t=" + Uri.encode(u.getQueryParameter("t"));
    }
    static int pendingCount(Context c) { String[] f = dir(c).list((d, n) -> n.endsWith(".up")); return f == null ? 0 : f.length; }
    private void sendSoon() { final Context app = getApplicationContext(); new Thread(() -> sendPending(app)).start(); }

    static synchronized void sendPending(Context c) {
        File[] fs = dir(c).listFiles((d, n) -> n.endsWith(".up")); if (fs == null || fs.length == 0) return;
        Arrays.sort(fs);
        String base = base(c); if (base == null) return;
        int sent = 0;
        for (File f : fs) {
            String[] p = f.getName().replace(".up", "").split("_", -1); // id, n, dur, kind, cont (בגרסה הקודמת – בלי cont)
            if (p.length != 4 && p.length != 5) { f.delete(); continue; }
            try {
                boolean hold = "3".equals(p[3]); String ct = p.length == 5 && !p[4].isEmpty() ? "&cont=" + p[4] : "";
                String url = base + "&id=" + p[0] + ("zzz".equals(p[1]) ? "&fin=1&sid=" + (p.length == 5 ? p[4] : "") : "&n=" + Integer.parseInt(p[1]) + "&dur=" + p[2] + "&last=" + ("0".equals(p[3]) ? 0 : 1) + ct + "&mime=audio%2Fmp4&src=app") + (hold ? "&hold=1" : "");
                HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
                h.setConnectTimeout(15000); h.setReadTimeout(120000); h.setRequestMethod("POST"); h.setDoOutput(true);
                h.setFixedLengthStreamingMode(f.length());
                h.setRequestProperty("Content-Type", "audio/mp4"); h.setRequestProperty("User-Agent", "GatesApp/1");
                try (OutputStream o = h.getOutputStream(); FileInputStream in = new FileInputStream(f)) { byte[] b = new byte[65536]; int k; while ((k = in.read(b)) > 0) o.write(b, 0, k); }
                int code = h.getResponseCode();
                if (code == 200 || code == 403 || code == 400) { f.delete(); sent++; } // 403 = לא הקישור של הבעלים; 400 = קובץ פגום – אין טעם לנסות שוב
                else return;
            } catch (Exception e) { msg = "📵 אין רשת – ההקלטה תישלח כשתחזור"; return; }
        }
        if (sent > 0 && !on && pendingCount(c) == 0) msg = "✅ ההקלטה נשלחה – הסיכום יגיע בוואטסאפ"; else if (sent > 0 && paused) msg = "⏸ נשמר – אפשר להמשיך מכל מכשיר";
    }
}
