package il.israel.gates;

import android.app.Activity;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Random;

/**
 * ⏰ שעון מעורר ברטט (13/12, הבעלים). רשימת שלבים (1–8), לכל שלב: אורך (או "עד שמכבים"), סוג רטט, עוצמה (%), קצב,
 * צליל (בלי / של הטלפון / לבחירה), ווליום, ואיך מכבים: אי אפשר / כפתור / לחיצה ארוכה / קוד / טביעת אצבע / קוד + טביעת אצבע /
 * תרגילי חשבון / לנער את הטלפון. כללי: ממתי אפשר לכבות, סבבים, עלייה הדרגתית של הצליל, התראה צפה לפני הצלצול.
 * ברירת מחדל (מה שהבעלים ביקש): דקה רטט + קוד, ואז 10 דק׳ רטט + צלצול + כפתור. הקוד נשמר רק כגיבוב (SHA-256 + מלח).
 * טביעת אצבע שלא זמינה (אין חיישן / נחסם אחרי ניסיונות) → אפשר במקומה את הקוד.
 */
final class Alarm {
    private Alarm() {}
    static final int MIN_CODE = 6, MAX_STAGES = 8;
    static final String[] DAYS = {"א", "ב", "ג", "ד", "ה", "ו", "ש"};
    static final String[] VIB = {"רציף", "פעימות", "דופק לב", "מהיר", "גלים", "SOS", "מתחזק לאט", "נקישות כפולות", "ארוך־קצר", "מדרגות", "אקראי"};
    static final String[] STOP = {"אי אפשר לכבות", "כפתור", "לחיצה ארוכה", "קוד סודי", "טביעת אצבע", "קוד ואז טביעת אצבע", "תרגילי חשבון", "לנער את הטלפון"};
    static final int ST_NONE = 0, ST_BTN = 1, ST_HOLD = 2, ST_CODE = 3, ST_FP = 4, ST_BOTH = 5, ST_MATH = 6, ST_SHAKE = 7;

    static SharedPreferences sp(Context c) { return c.getSharedPreferences("gates", Context.MODE_PRIVATE); }
    static boolean hasCode(Context c) { return sp(c).getString("alHash", null) != null; }

    // ------------------------------------------------------------------ שלב
    static final class St {
        int sec = 60, vib = 1, pow = 100, speed = 100, vol = 85, stop = ST_CODE; // sec 0 = עד שמכבים (עד שעה); vol -1 = לפי הטלפון
        String snd = "none"; // "none" = בלי, "" = צליל השעון של הטלפון, אחרת כתובת צליל
        JSONObject json() {
            JSONObject o = new JSONObject();
            try { o.put("sec", sec).put("vib", vib).put("pow", pow).put("speed", speed).put("vol", vol).put("stop", stop).put("snd", snd); } catch (Exception ignored) {}
            return o;
        }
        static St of(JSONObject o) {
            St s = new St();
            s.sec = o.optInt("sec", 60); s.vib = Math.min(VIB.length - 1, o.optInt("vib", 1)); s.pow = o.optInt("pow", 100); s.speed = o.optInt("speed", 100);
            s.vol = o.optInt("vol", 85); s.stop = Math.min(STOP.length - 1, o.optInt("stop", ST_CODE)); s.snd = o.optString("snd", "none");
            return s;
        }
        St copy() { return of(json()); }
        boolean sound() { return !"none".equals(snd); }
    }

    static List<St> stages(Context c) {
        List<St> L = new ArrayList<>();
        try { JSONArray a = new JSONArray(sp(c).getString("alStages", "")); for (int i = 0; i < a.length(); i++) L.add(St.of(a.getJSONObject(i))); } catch (Exception ignored) {}
        SharedPreferences p = sp(c);
        if (L.isEmpty() && p.contains("al1Sec") || L.isEmpty() && p.contains("al1Stop")) { // הגדרות מהגרסה הקודמת (שני שלבים קבועים)
            int[] stp = {ST_NONE, ST_BTN, ST_CODE, ST_FP, ST_BOTH}, pw = {30, 65, 100};
            St a = new St(); a.sec = p.getInt("al1Sec", 60); a.vib = p.getInt("al1Vib", 1); a.pow = pw[Math.min(2, p.getInt("al1Pow", 2))];
            a.stop = stp[Math.min(4, p.getInt("al1Stop", 2))]; a.snd = "none";
            St b = new St(); b.sec = p.getInt("al2Min", 10) * 60; b.vib = p.getInt("al2Vib", 0); b.pow = pw[Math.min(2, p.getInt("al2Pow", 2))];
            b.stop = stp[Math.min(4, p.getInt("al2Stop", 1))]; b.snd = p.getString("alSound", ""); b.vol = p.getInt("alVol", 85);
            L.add(a); L.add(b); save(c, L);
            p.edit().putInt("alRounds", p.getBoolean("alAgain", false) ? 3 : 1).putInt("alRampSec", p.getBoolean("alRamp", true) ? 30 : 0)
                    .remove("al1Sec").remove("al1Stop").apply();
        }
        if (L.isEmpty()) { // ברירת המחדל
            St a = new St(); a.sec = 60; a.vib = 1; a.pow = 100; a.stop = ST_CODE; a.snd = "none";
            St b = new St(); b.sec = 600; b.vib = 0; b.pow = 100; b.stop = ST_BTN; b.snd = ""; b.vol = 85;
            L.add(a); L.add(b);
        }
        return L;
    }
    static void save(Context c, List<St> L) {
        JSONArray a = new JSONArray(); for (St s : L) a.put(s.json());
        sp(c).edit().putString("alStages", a.toString()).apply();
    }

    static int lockSec(Context c) { return sp(c).getInt("alLock", 0); }
    static int rounds(Context c) { return sp(c).getInt("alRounds", 1); }
    static int rampSec(Context c) { return sp(c).getInt("alRampSec", 30); }
    static int preMin(Context c) { return sp(c).getInt("alPre", 15); }
    static int mathN(Context c) { return sp(c).getInt("alMathN", 2); }
    static int shakeN(Context c) { return sp(c).getInt("alShakeN", 30); }
    static int holdSec(Context c) { return sp(c).getInt("alHold", 5); }

    static String hash(String salt, String code) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest((salt + ":" + code).getBytes("UTF-8"));
            StringBuilder s = new StringBuilder(); for (byte b : d) s.append(String.format("%02x", b)); return s.toString();
        } catch (Exception e) { return ""; }
    }
    static void setCode(Context c, String code) {
        byte[] r = new byte[16]; new SecureRandom().nextBytes(r);
        StringBuilder s = new StringBuilder(); for (byte b : r) s.append(String.format("%02x", b));
        sp(c).edit().putString("alSalt", s.toString()).putString("alHash", hash(s.toString(), code)).apply();
    }
    static boolean check(Context c, String code) {
        String h = sp(c).getString("alHash", null);
        return h != null && MessageDigest.isEqual(h.getBytes(), hash(sp(c).getString("alSalt", ""), code).getBytes());
    }

    static String dur(int sec) {
        if (sec <= 0) return "עד שמכבים";
        if (sec < 60) return sec + " שנ׳";
        if (sec % 60 == 0) return sec == 60 ? "דקה" : (sec / 60) + " דק׳";
        return (sec / 60) + ":" + String.format("%02d", sec % 60) + " דק׳";
    }
    /** הערכים בפס של זמן: 5 שנ׳ … שעה (from=0 – גם 0) */
    static int[] durVals(int from) {
        ArrayList<Integer> L = new ArrayList<>();
        for (int s = 5; s <= 60; s += 5) L.add(s);
        for (int s = 75; s <= 180; s += 15) L.add(s);
        for (int s = 210; s <= 600; s += 30) L.add(s);
        for (int s = 660; s <= 3600; s += 60) L.add(s);
        if (from == 0) L.add(0, 0);
        int[] a = new int[L.size()]; for (int i = 0; i < a.length; i++) a[i] = L.get(i); return a;
    }
    static int[] range(int a, int b, int step) { int n = (b - a) / step + 1; int[] r = new int[n]; for (int i = 0; i < n; i++) r[i] = a + i * step; return r; }

    /** תבנית רטט: זמנים + עוצמות (0 = הפסקה); speed באחוזים (100 = רגיל) */
    static long[][] pattern(int type, int amp, int speed) {
        ArrayList<long[]> L = new ArrayList<>();
        switch (type) {
            case 0: L.add(new long[]{5000, amp}); break;
            case 2: L.add(new long[]{120, amp}); L.add(new long[]{110, 0}); L.add(new long[]{200, amp}); L.add(new long[]{750, 0}); break;
            case 3: L.add(new long[]{160, amp}); L.add(new long[]{110, 0}); break;
            case 4: for (int i = 0; i < 20; i++) L.add(new long[]{100, Math.max(1, Math.round(amp * (0.15f + 0.85f * (float) Math.sin(Math.PI * i / 19))))}); L.add(new long[]{300, 0}); break;
            case 5: for (int k = 0; k < 3; k++) for (int i = 0; i < 3; i++) { L.add(new long[]{k == 1 ? 500 : 150, amp}); L.add(new long[]{150, 0}); } L.add(new long[]{900, 0}); break;
            case 7: L.add(new long[]{80, amp}); L.add(new long[]{90, 0}); L.add(new long[]{80, amp}); L.add(new long[]{650, 0}); break;
            case 8: L.add(new long[]{1200, amp}); L.add(new long[]{200, 0}); L.add(new long[]{200, amp}); L.add(new long[]{450, 0}); break;
            case 9: for (int i = 1; i <= 4; i++) L.add(new long[]{400, Math.max(1, amp * i / 4)}); L.add(new long[]{400, 0}); break;
            case 10: { Random r = new Random(); for (int i = 0; i < 12; i++) { L.add(new long[]{60 + r.nextInt(500), Math.max(1, amp * (40 + r.nextInt(61)) / 100)}); L.add(new long[]{60 + r.nextInt(350), 0}); } break; }
            default: L.add(new long[]{900, amp}); L.add(new long[]{350, 0});
        }
        float k = 100f / Math.max(25, speed);
        long[] t = new long[L.size()], a = new long[L.size()];
        for (int i = 0; i < L.size(); i++) { t[i] = Math.max(20, Math.round(L.get(i)[0] * k)); a[i] = L.get(i)[1]; }
        return new long[][]{t, a};
    }
    static int amp(int pct) { return Math.max(1, Math.min(255, Math.round(255 * pct / 100f))); }

    static Vibrator vibrator(Context c) {
        return Build.VERSION.SDK_INT >= 31 ? c.getSystemService(VibratorManager.class).getDefaultVibrator() : c.getSystemService(Vibrator.class);
    }
    /** מתחיל רטט חוזר; repeat=false – פעם אחת */
    static void vibrate(Vibrator v, int type, int amp, int speed, boolean repeat) {
        if (v == null) return;
        v.cancel();
        long[][] p = pattern(type == 6 ? 1 : type, amp, speed);
        VibrationEffect e;
        if (v.hasAmplitudeControl()) {
            int[] a = new int[p[1].length]; for (int i = 0; i < a.length; i++) a[i] = (int) p[1][i];
            e = VibrationEffect.createWaveform(p[0], a, repeat ? 0 : -1);
        } else { // בלי שליטה בעוצמה: מתחילים בהפסקה ומתחלפים
            ArrayList<Long> t = new ArrayList<>(); boolean on = false; t.add(0L);
            for (int i = 0; i < p[0].length; i++) {
                boolean o = p[1][i] > 0;
                if (o == on) t.set(t.size() - 1, t.get(t.size() - 1) + p[0][i]); else { t.add(p[0][i]); on = o; }
            }
            long[] x = new long[t.size()]; for (int i = 0; i < x.length; i++) x[i] = t.get(i);
            e = VibrationEffect.createWaveform(x, repeat ? 0 : -1);
        }
        v.vibrate(e, new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build());
    }

    /** הזמן הבא לצלצול (ימים: ביט 0 = ראשון; 0 ימים = פעם אחת); 0 = כבוי */
    static long next(Context c) {
        SharedPreferences p = sp(c);
        if (!p.getBoolean("alOn", false)) return 0;
        int h = p.getInt("alH", 7), m = p.getInt("alM", 0), days = p.getInt("alDays", 127);
        Calendar k = Calendar.getInstance();
        k.set(Calendar.HOUR_OF_DAY, h); k.set(Calendar.MINUTE, m); k.set(Calendar.SECOND, 0); k.set(Calendar.MILLISECOND, 0);
        long now = System.currentTimeMillis();
        for (int i = 0; i < 8; i++) {
            if (k.getTimeInMillis() > now + 1000 && (days == 0 || (days & (1 << (k.get(Calendar.DAY_OF_WEEK) - 1))) != 0)) return k.getTimeInMillis();
            k.add(Calendar.DAY_OF_YEAR, 1);
        }
        return 0;
    }

    private static PendingIntent firePi(Context c, boolean test) {
        return PendingIntent.getBroadcast(c, test ? 7702 : 7701, new Intent(c, Receiver.class).putExtra("test", test),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
    private static PendingIntent prePi(Context c) {
        return PendingIntent.getBroadcast(c, 7706, new Intent(c, Receiver.class).putExtra("pre", true), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** קובע מחדש (אחרי שינוי / הפעלה של הטלפון / עדכון). מחזיר שגיאה בעברית או null */
    static String schedule(Context c) {
        AlarmManager am = c.getSystemService(AlarmManager.class);
        long t = next(c);
        am.cancel(firePi(c, false)); am.cancel(prePi(c));
        if (t == 0) { preCancel(c); return null; }
        if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) return "אין הרשאה לשעון מדויק (בהרשאות למטה)";
        try {
            PendingIntent show = PendingIntent.getActivity(c, 7703, new Intent(c, SetActivity.class), PendingIntent.FLAG_IMMUTABLE);
            am.setAlarmClock(new AlarmManager.AlarmClockInfo(t, show), firePi(c, false));
            long had = sp(c).getLong("alPreFor", 0);
            if (had != 0 && had != t) preCancel(c); // השעה השתנתה
            int pre = preMin(c);
            if (pre > 0) {
                long at = t - pre * 60_000L;
                if (at > System.currentTimeMillis()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, prePi(c));
                else if (sp(c).getLong("alPreFor", 0) != t) preShow(c, t); // כבר בתוך הזמן שלפני
            } else if (had != 0) preCancel(c);
            return null;
        } catch (Exception e) { return "השעון לא נקבע: " + e.getMessage(); }
    }

    /** 🔔 התראה צפה (גם במסך הנעילה) לפני הצלצול */
    static void preShow(Context c, long t) {
        if (t <= System.currentTimeMillis()) return;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel("alarm_pre", "⏰ לפני השעון המעורר", NotificationManager.IMPORTANCE_HIGH);
        ch.setSound(null, null); ch.enableVibration(false); ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(ch);
        Calendar k = Calendar.getInstance(); k.setTimeInMillis(t);
        long left = Math.max(1, Math.round((t - System.currentTimeMillis()) / 60000.0));
        PendingIntent open = PendingIntent.getActivity(c, 7707, new Intent(c, SetActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(c, "alarm_pre").setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("⏰ השעון המעורר יתחיל בעוד " + left + " דק׳")
                .setContentText("ב-" + String.format("%02d:%02d", k.get(Calendar.HOUR_OF_DAY), k.get(Calendar.MINUTE)) + " · " + stages(c).size() + " שלבים")
                .setCategory(Notification.CATEGORY_REMINDER).setVisibility(Notification.VISIBILITY_PUBLIC)
                .setWhen(t).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true)
                .setTimeoutAfter(t - System.currentTimeMillis()).setContentIntent(open).setAutoCancel(true).build();
        try { nm.notify(7708, n); sp(c).edit().putLong("alPreFor", t).apply(); } catch (Exception ignored) {}
    }
    static void preCancel(Context c) {
        try { c.getSystemService(NotificationManager.class).cancel(7708); } catch (Exception ignored) {}
        sp(c).edit().putLong("alPreFor", 0).apply();
    }

    static void testSoon(Context c) {
        AlarmManager am = c.getSystemService(AlarmManager.class);
        try { am.setAlarmClock(new AlarmManager.AlarmClockInfo(System.currentTimeMillis() + 5000, null), firePi(c, true)); }
        catch (Exception e) { c.startForegroundService(new Intent(c, RingService.class).putExtra("test", true)); }
    }

    static String when(long t) {
        if (t == 0) return "כבוי";
        Calendar k = Calendar.getInstance(); k.setTimeInMillis(t);
        Calendar now = Calendar.getInstance();
        int dd = k.get(Calendar.DAY_OF_YEAR) - now.get(Calendar.DAY_OF_YEAR);
        if (dd < 0) dd += now.getActualMaximum(Calendar.DAY_OF_YEAR);
        String day = dd == 0 ? "היום" : dd == 1 ? "מחר" : "ביום " + DAYS[k.get(Calendar.DAY_OF_WEEK) - 1] + "׳";
        long left = (t - System.currentTimeMillis()) / 60000;
        return day + " ב-" + String.format("%02d:%02d", k.get(Calendar.HOUR_OF_DAY), k.get(Calendar.MINUTE)) + " (בעוד " + (left / 60) + " שע׳ " + (left % 60) + " דק׳)";
    }

    static String stLine(St s) {
        return dur(s.sec) + " · רטט " + VIB[s.vib] + " " + s.pow + "%" + (s.sound() ? " + צלצול" : "") + " · " + STOP[s.stop];
    }
    /** תיאור קצר של כל התהליך */
    static String summary(Context c) {
        StringBuilder b = new StringBuilder();
        if (preMin(c) > 0) b.append("🔔 התראה ").append(preMin(c)).append(" דק׳ לפני\n");
        if (lockSec(c) > 0) b.append("🔒 ").append(dur(lockSec(c))).append(" ראשונות אי אפשר לכבות בכלל\n");
        List<St> L = stages(c);
        for (int i = 0; i < L.size(); i++) b.append(i + 1).append(". ").append(stLine(L.get(i))).append(i < L.size() - 1 ? "\n" : "");
        if (rounds(c) > 1) b.append("\n🔁 לא כיבית – מתחיל שוב (עד ").append(rounds(c)).append(" סבבים)");
        return b.toString();
    }

    // ------------------------------------------------------------------ הפעלה
    public static class Receiver extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent i) {
            if (i.getBooleanExtra("pre", false)) { long t = next(c); if (t > 0 && t - System.currentTimeMillis() < (preMin(c) + 2) * 60_000L) preShow(c, t); return; }
            boolean test = i.getBooleanExtra("test", false);
            LocalEngine.log("⏰ שעון מעורר" + (test ? " (בדיקה)" : "") + " – מתחיל");
            if (!test) preCancel(c);
            try { c.startForegroundService(new Intent(c, RingService.class).putExtra("test", test)); }
            catch (Exception e) { LocalEngine.log("⏰ שעון מעורר – ההפעלה נכשלה: " + e.getMessage()); }
            if (!test) {
                if (sp(c).getInt("alDays", 127) == 0) sp(c).edit().putBoolean("alOn", false).apply(); // פעם אחת
                schedule(c);
            }
        }
    }

    // ------------------------------------------------------------------ הרטט והצלצול (שירות – ממשיך גם כשהמסך כבוי)
    public static class RingService extends Service {
        static volatile int stage = 0; // 0 = לא מצלצל, אחרת מספר השלב (1…)
        static volatile int total = 0;
        static volatile St cur = null;
        static volatile boolean visible = false, test = false;
        static volatile long stageEnd = 0, lockUntil = 0, stageStart = 0;
        private final Handler h = new Handler(Looper.getMainLooper());
        private Vibrator vib; private MediaPlayer mp; private String mpSnd = null; private PowerManager.WakeLock wl;
        private int volBefore = -1, round = 0; private List<St> L;

        static void stop(Context c, String why) {
            LocalEngine.log("⏰ שעון מעורר – נעצר (" + why + ")");
            stage = 0;
            c.stopService(new Intent(c, RingService.class));
        }
        /** איך אפשר לכבות עכשיו (ST_NONE בזמן הנעילה) */
        static int method() {
            St s = cur;
            if (stage == 0 || s == null || System.currentTimeMillis() < lockUntil) return ST_NONE;
            return s.stop;
        }

        @Override public IBinder onBind(Intent i) { return null; }

        @Override public int onStartCommand(Intent i, int f, int id) {
            if (stage != 0) return START_NOT_STICKY;
            test = i != null && i.getBooleanExtra("test", false);
            NotificationManager nm = getSystemService(NotificationManager.class);
            NotificationChannel ch = new NotificationChannel("alarm", "⏰ שעון מעורר", NotificationManager.IMPORTANCE_HIGH);
            ch.setSound(null, null); ch.enableVibration(false); ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC); ch.setBypassDnd(true);
            nm.createNotificationChannel(ch);
            PendingIntent full = PendingIntent.getActivity(this, 7704, ringIntent(this), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(this, "alarm").setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle("⏰ בוקר טוב").setContentText("השעון המעורר פועל")
                    .setCategory(Notification.CATEGORY_ALARM).setOngoing(true).setFullScreenIntent(full, true).setContentIntent(full).build();
            if (Build.VERSION.SDK_INT >= 34) startForeground(7705, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(7705, n);
            wl = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "gates:alarm");
            wl.acquire(10 * 3600_000L);
            vib = vibrator(this);
            L = stages(this); total = L.size();
            lockUntil = System.currentTimeMillis() + 1000L * (test ? Math.min(lockSec(this), 5) : lockSec(this));
            run(0);
            open();
            h.postDelayed(watch, 2500);
            return START_NOT_STICKY;
        }

        private void run(int idx) {
            h.removeCallbacks(grow); h.removeCallbacks(nextR);
            St s = L.get(idx); cur = s; stage = idx + 1; stageStart = System.currentTimeMillis();
            long len = s.sec <= 0 ? 3600_000L : s.sec * 1000L;
            if (test) len = Math.min(len, s.sound() ? 30_000 : 10_000);
            stageEnd = stageStart + len;
            LocalEngine.log("⏰ שעון מעורר – שלב " + stage + " מתוך " + total);
            vibrate(vib, s.vib, s.vib == 6 ? amp(15) : amp(s.pow), s.speed, true);
            if (s.vib == 6) h.postDelayed(grow, 6000);
            if (s.sound()) playSound(s); else stopSound();
            h.postDelayed(nextR, len);
        }

        private final Runnable nextR = () -> {
            if (stage == 0) return;
            if (stage < total) { run(stage); return; }
            if (++round < rounds(this)) { run(0); return; }
            stop(this, "נגמר הזמן בלי כיבוי");
        };

        /** "מתחזק לאט": מ-15% עד העוצמה שנבחרה (לאורך השלב, ובשלב "עד שמכבים" – ב-2 דק׳) */
        private final Runnable grow = new Runnable() { @Override public void run() {
            St s = cur;
            if (stage == 0 || s == null || s.vib != 6) return;
            long span = s.sec <= 0 ? 120_000 : Math.max(1, stageEnd - stageStart);
            float k = Math.min(1f, (System.currentTimeMillis() - stageStart) / (float) span);
            vibrate(vib, 1, amp(Math.round(15 + (s.pow - 15) * k)), s.speed, true);
            if (k < 1) h.postDelayed(this, 6000);
        }};

        /** מסך השעון יצא מהתצוגה (בית / אפליקציה אחרת) – פותחים שוב */
        private final Runnable watch = new Runnable() { @Override public void run() {
            if (stage == 0) return;
            if (!visible) open();
            h.postDelayed(this, 2500);
        }};

        private void open() { try { startActivity(ringIntent(this)); } catch (Exception ignored) {} }

        private void playSound(St s) {
            try {
                AudioManager am = getSystemService(AudioManager.class);
                if (s.vol > 0) {
                    int max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM);
                    if (volBefore < 0) volBefore = am.getStreamVolume(AudioManager.STREAM_ALARM);
                    am.setStreamVolume(AudioManager.STREAM_ALARM, Math.max(1, Math.round(max * s.vol / 100f)), 0);
                }
                if (mp != null && s.snd.equals(mpSnd)) return; // אותו צליל ממשיך לשלב הבא
                stopSound();
                Uri u = s.snd.isEmpty() ? RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) : Uri.parse(s.snd);
                if (u == null) u = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
                mp = new MediaPlayer(); mpSnd = s.snd;
                mp.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
                try { mp.setDataSource(this, u); } catch (Exception e) { mp.reset(); mp.setDataSource(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)); }
                mp.setLooping(true); mp.prepare();
                int r = rampSec(this);
                if (r > 0) { // עולה בהדרגה
                    mp.setVolume(0.1f, 0.1f);
                    final MediaPlayer m = mp;
                    for (int i = 1; i <= 10; i++) { final float x = 0.1f + 0.09f * i; h.postDelayed(() -> { try { if (mp == m) m.setVolume(x, x); } catch (Exception ignored) {} }, i * r * 100L); }
                }
                mp.start();
            } catch (Exception e) { LocalEngine.log("⏰ שעון מעורר – הצלצול נכשל: " + e.getMessage()); }
        }

        private void stopSound() {
            if (mp != null) { try { mp.stop(); mp.release(); } catch (Exception ignored) {} mp = null; mpSnd = null; }
        }

        @Override public void onDestroy() {
            stage = 0; cur = null;
            h.removeCallbacksAndMessages(null);
            if (vib != null) vib.cancel();
            stopSound();
            if (volBefore >= 0) try { getSystemService(AudioManager.class).setStreamVolume(AudioManager.STREAM_ALARM, volBefore, 0); } catch (Exception ignored) {}
            if (wl != null && wl.isHeld()) wl.release();
            super.onDestroy();
        }
    }

    static Intent ringIntent(Context c) {
        return new Intent(c, RingActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NO_USER_ACTION);
    }

    // ------------------------------------------------------------------ מסך הצלצול
    public static class RingActivity extends Activity implements SensorEventListener {
        private final Handler h = new Handler(Looper.getMainLooper());
        private final StringBuilder code = new StringBuilder();
        private TextView dots, msg, clock, title, task; private Button off, fp, hold; private LinearLayout pad;
        private boolean codeOk = false, fpFallback = false, fpBusy = false, sensorOn = false;
        private int lastStage = -1, mathLeft = 0, mathAns = 0, shakes = 0;
        private long holdAt = 0, lastShake = 0;
        private SensorManager sm;

        @Override protected void onCreate(Bundle b) {
            super.onCreate(b);
            if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true); }
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
            getWindow().setStatusBarColor(Color.BLACK); getWindow().setNavigationBarColor(Color.BLACK);
            sm = getSystemService(SensorManager.class);
            LinearLayout root = new LinearLayout(this);
            root.setOrientation(LinearLayout.VERTICAL); root.setGravity(Gravity.CENTER_HORIZONTAL);
            root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
            root.setPadding(Ui.dp(this, 20), Ui.dp(this, 36), Ui.dp(this, 20), Ui.dp(this, 20));
            clock = Ui.text(this, "", 64, Color.WHITE, true); clock.setGravity(Gravity.CENTER); root.addView(clock);
            title = Ui.text(this, "", 18, Color.parseColor("#CBD5E1"), true); title.setGravity(Gravity.CENTER); title.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 12)); root.addView(title);
            task = Ui.text(this, "", 30, Color.parseColor("#FDE68A"), true); task.setGravity(Gravity.CENTER); root.addView(task);
            dots = Ui.text(this, "", 30, Color.WHITE, true); dots.setGravity(Gravity.CENTER); dots.setMinHeight(Ui.dp(this, 44)); root.addView(dots);
            msg = Ui.text(this, "", 15, Color.parseColor("#F87171"), true); msg.setGravity(Gravity.CENTER); msg.setMinHeight(Ui.dp(this, 26)); root.addView(msg);
            pad = new LinearLayout(this); pad.setOrientation(LinearLayout.VERTICAL); root.addView(pad);
            String[] keys = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "⌫", "0", "✓"};
            for (int r = 0; r < 4; r++) {
                LinearLayout row = new LinearLayout(this); row.setLayoutDirection(View.LAYOUT_DIRECTION_LTR); row.setGravity(Gravity.CENTER);
                for (int k = 0; k < 3; k++) {
                    final String s = keys[r * 3 + k];
                    Button bt = new Button(this); bt.setText(s); bt.setTextSize(26); bt.setTextColor(Color.WHITE); bt.setAllCaps(false);
                    bt.setBackground(Ui.round(Color.parseColor(s.equals("✓") ? "#2563EB" : "#1E293B"), Ui.dp(this, 40)));
                    bt.setStateListAnimator(null);
                    bt.setOnClickListener(v -> key(s));
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(this, 76), Ui.dp(this, 76)); lp.setMargins(Ui.dp(this, 9), Ui.dp(this, 6), Ui.dp(this, 9), Ui.dp(this, 6));
                    row.addView(bt, lp);
                }
                pad.addView(row);
            }
            fp = big(root, "👆  טביעת אצבע", "#7C3AED"); fp.setOnClickListener(v -> finger());
            off = big(root, "⏹️  כבה את השעון", "#16A34A"); off.setOnClickListener(v -> { if (RingService.method() == ST_BTN) done("כפתור"); });
            hold = big(root, "✋  החזק כדי לכבות", "#D97706");
            hold.setOnTouchListener((v, e) -> {
                if (e.getAction() == MotionEvent.ACTION_DOWN) holdAt = System.currentTimeMillis();
                else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) holdAt = 0;
                return true;
            });
            ScrollView sv = new ScrollView(this); sv.setBackgroundColor(Color.parseColor("#0B1220")); sv.addView(root); setContentView(sv);
            tick.run();
        }

        private Button big(LinearLayout root, String s, String color) {
            Button b = new Button(this); b.setText(s); b.setTextSize(22); b.setTextColor(Color.WHITE); b.setAllCaps(false);
            b.setBackground(Ui.round(Color.parseColor(color), Ui.dp(this, 20))); b.setStateListAnimator(null);
            b.setPadding(0, Ui.dp(this, 16), 0, Ui.dp(this, 16));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT); lp.setMargins(0, Ui.dp(this, 14), 0, 0);
            root.addView(b, lp);
            return b;
        }

        private void newMath() {
            Random r = new Random();
            int a = 12 + r.nextInt(18), b = 3 + r.nextInt(7), c = 10 + r.nextInt(90);
            mathAns = a * b + c;
            task.setText(a + " × " + b + " + " + c + " = ?");
        }

        private final Runnable tick = new Runnable() { @Override public void run() {
            if (RingService.stage == 0) { finish(); return; }
            int m = RingService.method();
            if (RingService.stage != lastStage) {
                lastStage = RingService.stage; codeOk = false; code.setLength(0); dots.setText(""); msg.setText("");
                mathLeft = mathN(RingActivity.this); shakes = 0; task.setText(""); mathAns = 0;
            }
            Calendar k = Calendar.getInstance();
            clock.setText(String.format("%02d:%02d", k.get(Calendar.HOUR_OF_DAY), k.get(Calendar.MINUTE)));
            long now = System.currentTimeMillis();
            St s = RingService.cur;
            long left = Math.max(0, (RingService.stageEnd - now) / 1000);
            String stg = "שלב " + RingService.stage + " מתוך " + RingService.total;
            String nextTxt = s != null && s.sec > 0 && RingService.stage < RingService.total ? " · עוד " + dur((int) Math.max(1, left)) + " לשלב הבא" : "";
            boolean wantCode = m == ST_CODE || (m == ST_BOTH && !codeOk) || ((m == ST_FP || m == ST_BOTH) && fpFallback && !codeOk);
            boolean wantFp = (m == ST_FP || (m == ST_BOTH && codeOk)) && !fpFallback;
            boolean math = m == ST_MATH;
            if (math && mathAns == 0) newMath();
            if (!math && mathAns != 0) { task.setText(""); mathAns = 0; }
            String t;
            if (now < RingService.lockUntil) t = "🔒 אי אפשר לכבות עוד " + ((RingService.lockUntil - now) / 1000 + 1) + " שנ׳";
            else if (m == ST_NONE) t = "📳 בשלב הזה אי אפשר לכבות";
            else if (m == ST_BTN) t = "🔔 אפשר לכבות בכפתור למטה";
            else if (m == ST_HOLD) t = "✋ להחזיק את הכפתור " + holdSec(RingActivity.this) + " שנ׳";
            else if (math) t = "🧮 פתור " + mathLeft + (mathLeft == 1 ? " תרגיל" : " תרגילים");
            else if (m == ST_SHAKE) t = "📱 לנער את הטלפון: " + shakes + " מתוך " + shakeN(RingActivity.this);
            else if (wantFp) t = m == ST_BOTH ? "✅ הקוד נכון – עכשיו טביעת אצבע" : "👆 לכיבוי – טביעת אצבע";
            else t = "🔢 לכיבוי – הקש את הקוד הסודי" + (m == ST_BOTH ? " ואז טביעת אצבע" : "");
            title.setText(stg + nextTxt + "\n" + t);
            boolean pd = wantCode || math;
            pad.setVisibility(pd ? View.VISIBLE : View.GONE);
            dots.setVisibility(pd ? View.VISIBLE : View.GONE);
            fp.setVisibility(wantFp ? View.VISIBLE : View.GONE);
            off.setVisibility(m == ST_BTN ? View.VISIBLE : View.GONE);
            hold.setVisibility(m == ST_HOLD ? View.VISIBLE : View.GONE);
            if (m == ST_HOLD) {
                int need = holdSec(RingActivity.this) * 1000;
                if (holdAt > 0) {
                    long held = now - holdAt;
                    if (held >= need) { done("לחיצה ארוכה"); return; }
                    hold.setText("✋  " + (int) (held * 100 / need) + "%");
                } else hold.setText("✋  החזק כדי לכבות");
            }
            sensor(m == ST_SHAKE);
            h.postDelayed(this, holdAt > 0 ? 100 : 400);
        }};

        private void sensor(boolean on) {
            if (on == sensorOn || sm == null) return;
            sensorOn = on;
            Sensor a = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            if (on && a != null) sm.registerListener(this, a, SensorManager.SENSOR_DELAY_GAME); else sm.unregisterListener(this);
        }
        @Override public void onSensorChanged(SensorEvent e) {
            float x = e.values[0], y = e.values[1], z = e.values[2];
            double g = Math.sqrt(x * x + y * y + z * z) / SensorManager.GRAVITY_EARTH;
            long now = System.currentTimeMillis();
            if (g > 2.0 && now - lastShake > 180) {
                lastShake = now; shakes++;
                if (shakes >= shakeN(this) && RingService.method() == ST_SHAKE) done("ניעור");
            }
        }
        @Override public void onAccuracyChanged(Sensor s, int a) {}

        private void key(String s) {
            msg.setText("");
            int m = RingService.method();
            if (s.equals("⌫")) { if (code.length() > 0) code.setLength(code.length() - 1); }
            else if (s.equals("✓")) {
                if (m == ST_MATH) {
                    boolean ok = code.toString().equals(String.valueOf(mathAns));
                    code.setLength(0); dots.setText("");
                    if (ok && --mathLeft <= 0) { done("תרגילי חשבון"); return; }
                    msg.setTextColor(Color.parseColor(ok ? "#4ADE80" : "#F87171")); msg.setText(ok ? "✅ נכון" : "❌ לא נכון – תרגיל חדש");
                    newMath(); return;
                }
                if (check(this, code.toString())) {
                    if (m == ST_BOTH && !fpFallback) { codeOk = true; code.setLength(0); dots.setText(""); finger(); return; }
                    if (m == ST_CODE || m == ST_BOTH || m == ST_FP) { done("קוד"); return; }
                }
                code.setLength(0); msg.setTextColor(Color.parseColor("#F87171")); msg.setText("❌ קוד שגוי");
            } else if (code.length() < 40) code.append(s);
            if (m == ST_MATH) { dots.setText(code.toString()); return; }
            StringBuilder d = new StringBuilder(); for (int i = 0; i < code.length(); i++) d.append("●");
            dots.setText(d.toString());
        }

        private void finger() {
            if (Build.VERSION.SDK_INT < 28) { fpFallback = true; msg.setText("אין טביעת אצבע בטלפון – הקש את הקוד"); return; }
            if (fpBusy) return;
            fpBusy = true;
            try {
                BiometricPrompt.Builder b = new BiometricPrompt.Builder(this).setTitle("⏰ כיבוי השעון").setSubtitle("טביעת אצבע")
                        .setNegativeButton("ביטול", getMainExecutor(), (d, w) -> fpBusy = false);
                if (Build.VERSION.SDK_INT >= 30) b.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG);
                b.build().authenticate(new CancellationSignal(), getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                    @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult r) { fpBusy = false; done("טביעת אצבע"); }
                    @Override public void onAuthenticationError(int code, CharSequence s) {
                        fpBusy = false;
                        if (code == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED || code == BiometricPrompt.BIOMETRIC_ERROR_CANCELED) return;
                        fpFallback = true; codeOk = false; // אין חיישן / נחסם – הקוד במקום
                        msg.setText("טביעת האצבע לא זמינה (" + s + ") – הקש את הקוד");
                    }
                    @Override public void onAuthenticationFailed() { msg.setText("❌ טביעת אצבע לא מוכרת"); }
                });
            } catch (Exception e) { fpBusy = false; fpFallback = true; msg.setText("טביעת האצבע לא זמינה – הקש את הקוד"); }
        }

        private void done(String why) {
            sensor(false);
            RingService.stop(this, why);
            h.removeCallbacksAndMessages(null);
            finish();
        }

        @Override protected void onResume() { super.onResume(); RingService.visible = true; }
        @Override protected void onPause() { super.onPause(); RingService.visible = false; }
        @Override public void onBackPressed() { /* אין יציאה בחזור */ }
        @Override protected void onDestroy() { sensor(false); h.removeCallbacksAndMessages(null); super.onDestroy(); }
    }

    // ------------------------------------------------------------------ מסך ההגדרה
    public static class SetActivity extends Activity {
        private Vibrator pv;
        private final Handler h = new Handler(Looper.getMainLooper());
        private int sndFor = -1;

        @Override protected void onCreate(Bundle b) { super.onCreate(b); Ui.theme(this); getWindow().setStatusBarColor(Color.parseColor("#1E3A8A")); pv = vibrator(this); }
        @Override protected void onResume() { super.onResume(); build(); }
        @Override protected void onPause() { super.onPause(); if (pv != null) pv.cancel(); }
        @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) { build(); }

        @Override protected void onActivityResult(int req, int rc, Intent data) {
            super.onActivityResult(req, rc, data);
            if (req == 41 && rc == RESULT_OK && data != null && sndFor >= 0) {
                Uri u = data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI);
                List<St> L = stages(this);
                if (sndFor < L.size()) { L.get(sndFor).snd = u == null ? "none" : u.toString(); save(this, L); }
                build();
            }
        }

        /** 13/12 (הבעלים: "כל שינוי מקפיץ למעלה"): אחרי בנייה מחדש חוזרים לאותו מקום בגלילה, וכל כרטיס מתקפל */
        private ScrollView cur;
        private static final java.util.HashMap<String, Boolean> OPEN = new java.util.HashMap<>();
        private void show(ScrollView sv) {
            final int y = cur != null ? cur.getScrollY() : 0;
            cur = sv; setContentView(sv);
            sv.post(() -> sv.scrollTo(0, y));
        }
        /** כרטיס מתקפל: לחיצה על הכותרת פותחת / סוגרת (נשמר כל עוד האפליקציה פתוחה) */
        private LinearLayout fold(LinearLayout root, String key, String title, boolean def) {
            boolean open = OPEN.containsKey(key) ? OPEN.get(key) : def;
            LinearLayout k = Ui.card(this, root, (open ? "▾  " : "◂  ") + title);
            final TextView t = (TextView) k.getChildAt(0);
            final LinearLayout body = new LinearLayout(this); body.setOrientation(LinearLayout.VERTICAL);
            body.setVisibility(open ? View.VISIBLE : View.GONE);
            if (!open) t.setPadding(0, 0, 0, 0);
            k.addView(body);
            t.setOnClickListener(v -> {
                boolean o = body.getVisibility() != View.VISIBLE;
                OPEN.put(key, o);
                body.setVisibility(o ? View.VISIBLE : View.GONE);
                t.setText((o ? "▾  " : "◂  ") + title);
                t.setPadding(0, 0, 0, o ? Ui.dp(this, 8) : 0);
            });
            return body;
        }

        private void build() {
            SharedPreferences p = sp(this);
            ScrollView sv = new ScrollView(this); sv.setBackgroundColor(Ui.BG);
            LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
            root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL); root.setPadding(0, 0, 0, Ui.dp(this, 28)); sv.addView(root);
            LinearLayout hero = Ui.hero(this, "⏰ שעון מעורר", "שלבים של רטט וצלצול – כל אחד נעצר רק כמו שתגדיר");
            TextView back = Ui.text(this, "→ חזרה", 16, Color.WHITE, true); back.setPadding(0, 0, 0, Ui.dp(this, 12));
            back.setOnClickListener(v -> finish()); hero.addView(back, 0); root.addView(hero);

            // --- הקוד ---
            boolean hc = hasCode(this);
            LinearLayout kc = fold(root, "code", hc ? "🔑 קוד הביטול · מוגדר" : "🔑 קודם – קוד ביטול סודי", !hc);
            Ui.note(this, kc, "לפחות " + MIN_CODE + " ספרות. נשמר רק בטלפון (מוצפן), ואין דרך לשחזר אותו – כדאי לרשום אותו בצד. גם כשבחרת טביעת אצבע, הקוד הוא הגיבוי אם החיישן לא זמין.");
            final EditText old = hc ? field(kc, "הקוד הנוכחי") : null;
            final EditText c1 = field(kc, hc ? "קוד חדש" : "קוד סודי"), c2 = field(kc, "שוב, לאימות");
            final TextView km = Ui.note(this, kc, "");
            Ui.button(this, kc, hc ? "💾 החלף קוד" : "💾 שמור קוד", !hc, v -> {
                String a = c1.getText().toString(), z = c2.getText().toString();
                if (old != null && !check(this, old.getText().toString())) { km.setText("❌ הקוד הנוכחי שגוי"); return; }
                if (a.length() < MIN_CODE) { km.setText("❌ צריך לפחות " + MIN_CODE + " ספרות"); return; }
                if (!a.equals(z)) { km.setText("❌ שני הקודים לא זהים"); return; }
                setCode(this, a); km.setText("✅ הקוד נשמר"); build();
            });
            if (!hc) { show(sv); return; }

            // --- השעה ---
            LinearLayout tc = fold(root, "when", "🕖 מתי · " + String.format("%02d:%02d", p.getInt("alH", 7), p.getInt("alM", 0)) + (p.getBoolean("alOn", false) ? "" : " · כבוי"), true);
            TextView bigT = Ui.text(this, String.format("%02d:%02d", p.getInt("alH", 7), p.getInt("alM", 0)), 48, Ui.INK, true);
            bigT.setGravity(Gravity.CENTER); tc.addView(bigT);
            bigT.setOnClickListener(v -> pickTime());
            Ui.button(this, tc, "✏️ שנה שעה", false, v -> pickTime());
            LinearLayout days = new LinearLayout(this); days.setGravity(Gravity.CENTER); days.setPadding(0, Ui.dp(this, 10), 0, 0);
            int dm = p.getInt("alDays", 127);
            for (int d = 0; d < 7; d++) {
                final int bit = 1 << d; boolean on = (dm & bit) != 0;
                TextView t = Ui.text(this, DAYS[d], 16, on ? Color.WHITE : Ui.MUTED, true); t.setGravity(Gravity.CENTER);
                t.setBackground(Ui.round(on ? Ui.PRI : Ui.SOFT, Ui.dp(this, 20)));
                t.setOnClickListener(v -> { p.edit().putInt("alDays", p.getInt("alDays", 127) ^ bit).apply(); after(); });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 40)); lp.setMargins(Ui.dp(this, 3), 0, Ui.dp(this, 3), 0);
                days.addView(t, lp);
            }
            tc.addView(days);
            Ui.note(this, tc, dm == 0 ? "בלי ימים מסומנים = פעם אחת בלבד" : "מצלצל בימים המסומנים");
            Switch sw = new Switch(this); sw.setText("השעון דלוק"); sw.setTextSize(16); sw.setTextColor(Ui.INK); sw.setChecked(p.getBoolean("alOn", false));
            sw.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 4));
            sw.setOnCheckedChangeListener((x, on) -> { p.edit().putBoolean("alOn", on).apply(); after(); });
            tc.addView(sw);
            String err = schedule(this);
            TextView st = Ui.text(this, err != null ? "⚠️ " + err : (p.getBoolean("alOn", false) ? "✅ יצלצל " : "") + when(next(this)), 15, err != null ? Ui.WARN : Ui.OK, true);
            st.setPadding(0, Ui.dp(this, 6), 0, 0); tc.addView(st);

            // --- מה יקרה ---
            LinearLayout sc = Ui.card(this, root, "📋 מה יקרה");
            sc.addView(Ui.text(this, summary(this), 14, Ui.INK, false));

            // --- השלבים ---
            final List<St> L = stages(this);
            for (int i = 0; i < L.size(); i++) stageCard(root, L, i);
            if (L.size() < MAX_STAGES) Ui.button(this, root, "➕ הוסף שלב", false, v -> {
                List<St> M = stages(this); St n = M.get(M.size() - 1).copy(); M.add(n); save(this, M);
                OPEN.put("st" + (M.size() - 1), true); build();
            });

            // --- כללי ---
            LinearLayout gc = fold(root, "gen", "⚙️ כללי · התראה " + (preMin(this) > 0 ? preMin(this) + " דק׳ לפני" : "כבויה") + " · " + (rounds(this) == 1 ? "סבב אחד" : rounds(this) + " סבבים"), false);
            row(gc, "🔔 התראה צפה לפני", preMin(this) > 0 ? preMin(this) + " דק׳ לפני" : "כבויה",
                    () -> slider("🔔 התראה לפני הצלצול (במסך הבית ובנעילה)", range(0, 120, 5), preMin(this), x -> x == 0 ? "כבויה" : x + " דק׳ לפני", null, false, x -> { sp(this).edit().putInt("alPre", x).apply(); schedule(this); }, null));
            row(gc, "🔒 ממתי אפשר לכבות", lockSec(this) == 0 ? "מההתחלה" : "אחרי " + dur(lockSec(this)),
                    () -> slider("🔒 זמן מההתחלה שבו שום דרך לא מכבה", durVals(0), lockSec(this), x -> x == 0 ? "מההתחלה" : "אחרי " + dur(x), null, false, x -> sp(this).edit().putInt("alLock", x).apply(), null));
            row(gc, "🔁 סבבים", rounds(this) == 1 ? "סבב אחד" : rounds(this) + " סבבים",
                    () -> slider("🔁 לא כיבית עד סוף השלב האחרון – מתחיל שוב משלב 1", range(1, 10, 1), rounds(this), x -> x == 1 ? "סבב אחד ונעצר" : x + " סבבים", null, false, x -> sp(this).edit().putInt("alRounds", x).apply(), null));
            row(gc, "📈 הצליל עולה בהדרגה", rampSec(this) == 0 ? "לא – מיד חזק" : "ב-" + dur(rampSec(this)),
                    () -> slider("📈 הצלצול עולה בהדרגה", range(0, 180, 5), rampSec(this), x -> x == 0 ? "לא – מיד בעוצמה מלאה" : "ב-" + dur(x), null, false, x -> sp(this).edit().putInt("alRampSec", x).apply(), null));
            Ui.button(this, gc, "🔔 הצג את ההתראה לדוגמה", false, v -> preShow(this, System.currentTimeMillis() + Math.max(1, preMin(this)) * 60_000L));

            LinearLayout oc = fold(root, "stopset", "🛑 הגדרות הכיבוי · " + mathN(this) + " תרגילים · " + shakeN(this) + " נענועים · " + holdSec(this) + " שנ׳", false);
            row(oc, "🧮 תרגילי חשבון", mathN(this) + (mathN(this) == 1 ? " תרגיל" : " תרגילים"),
                    () -> slider("🧮 כמה תרגילים לפתור ברצף", range(1, 10, 1), mathN(this), x -> x + (x == 1 ? " תרגיל" : " תרגילים"), null, false, x -> sp(this).edit().putInt("alMathN", x).apply(), null));
            row(oc, "📱 ניעור", shakeN(this) + " נענועים",
                    () -> slider("📱 כמה נענועים חזקים", range(10, 150, 5), shakeN(this), x -> x + " נענועים", null, false, x -> sp(this).edit().putInt("alShakeN", x).apply(), null));
            row(oc, "✋ לחיצה ארוכה", holdSec(this) + " שנ׳",
                    () -> slider("✋ כמה זמן להחזיק את הכפתור", range(2, 30, 1), holdSec(this), x -> x + " שנ׳", null, false, x -> sp(this).edit().putInt("alHold", x).apply(), null));

            // --- הרשאות ---
            NotificationManager nm = getSystemService(NotificationManager.class);
            AlarmManager am = getSystemService(AlarmManager.class);
            boolean exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms();
            boolean nt = Build.VERSION.SDK_INT < 33 || checkSelfPermission("android.permission.POST_NOTIFICATIONS") == 0;
            boolean fs = Build.VERSION.SDK_INT < 34 || nm.canUseFullScreenIntent();
            boolean ov = Settings.canDrawOverlays(this);
            boolean batt = getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());
            int ok = (exact ? 1 : 0) + (nt ? 1 : 0) + (fs ? 1 : 0) + (ov ? 1 : 0) + (batt ? 1 : 0);
            LinearLayout pc = fold(root, "perm", "🔐 הרשאות · " + ok + " מתוך 5" + (ok == 5 ? " ✓" : ""), ok < 5);
            Ui.step(this, pc, 1, exact, "שעון מדויק", "כדי שיתחיל בדיוק בזמן", "פתח", v -> open(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM));
            Ui.step(this, pc, 2, nt, "התראות", "בלי זה המסך וההתראה לפני לא מופיעים", "אפשר", v -> requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 4));
            Ui.step(this, pc, 3, fs, "מסך מלא מעל הנעילה", "המסך של השעון נפתח על מסך כבוי", "פתח", v -> open("android.settings.MANAGE_APP_USE_FULL_SCREEN_INTENT"));
            Ui.step(this, pc, 4, ov, "הצגה מעל אפליקציות", "כדי שיציאה מהמסך תחזיר אותו מיד", "פתח", v -> open(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
            Ui.step(this, pc, 5, batt, "בלי חיסכון סוללה", "אחרת הטלפון עלול לעצור את השעון בלילה", "פתח", v -> open(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS));
            if (Build.MANUFACTURER.toLowerCase().matches(".*(xiaomi|redmi|poco).*"))
                Ui.note(this, pc, "בשיאומי: בהגדרות האפליקציה ← \"הרשאות נוספות\" ← להדליק \"הצגת חלונות קופצים בזמן ריצה ברקע\" ו\"הצגה במסך הנעילה\"; ובהתראות ← \"⏰ לפני השעון המעורר\" ← \"התראות צפות\".");

            LinearLayout xc = fold(root, "test", "🧪 בדיקה", false);
            Ui.note(this, xc, "בעוד 5 שניות, עם כל ההגדרות שלך אבל בקיצור: כל שלב עד 10 שנ׳ (עם צלצול – עד 30), נעילה עד 5 שנ׳.");
            Ui.button(this, xc, "🧪 נסה עכשיו", false, v -> { testSoon(this); Ui.note(this, xc, "⏳ מתחיל בעוד 5 שניות – אפשר לכבות את המסך"); });
            Ui.note(this, xc, "חשוב לדעת: כיבוי של הטלפון כולו או \"עצירה בכוח\" של האפליקציה בהגדרות כן יעצרו את השעון – את זה אנדרואיד לא מאפשר לחסום.");
            show(sv);
        }

        /** כרטיס של שלב אחד */
        private void stageCard(LinearLayout root, List<St> L0, final int i) {
            final St s = L0.get(i);
            LinearLayout c = fold(root, "st" + i, "שלב " + (i + 1) + " · " + stLine(s), false);
            row(c, "⏱️ אורך", dur(s.sec), () -> slider("⏱️ אורך שלב " + (i + 1), durVals(5), s.sec <= 0 ? 600 : s.sec, Alarm::dur, "עד שמכבים (עד שעה)", s.sec <= 0,
                    x -> edit(i, t -> t.sec = x), null));
            row(c, "📳 סוג רטט", VIB[s.vib], () -> pickVib(i));
            row(c, "💪 עוצמת רטט", s.pow + "%", () -> slider("💪 עוצמת הרטט", range(5, 100, 5), s.pow, x -> x + "%", null, false,
                    x -> edit(i, t -> t.pow = x), x -> { St q = stages(this).get(i); vibrate(pv, q.vib, amp(x), q.speed, false); }));
            row(c, "🎚️ קצב", speedName(s.speed), () -> slider("🎚️ קצב הרטט", range(25, 300, 25), s.speed, SetActivity::speedName, null, false,
                    x -> edit(i, t -> t.speed = x),
                    x -> { St q = stages(this).get(i); vibrate(pv, q.vib, amp(q.pow), x, true); h.removeCallbacksAndMessages(null); h.postDelayed(() -> pv.cancel(), 3000); }));
            row(c, "🎵 צליל", soundName(s.snd), () -> pick("🎵 צליל בשלב " + (i + 1), new String[]{"🔇 בלי צליל – רק רטט", "⏰ צליל השעון של הטלפון", "🎶 לבחור צליל…"},
                    "none".equals(s.snd) ? 0 : s.snd.isEmpty() ? 1 : 2, x -> { if (x == 0) edit(i, t -> t.snd = "none"); else if (x == 1) edit(i, t -> t.snd = ""); else pickSound(i); }));
            if (s.sound()) row(c, "🔊 ווליום", s.vol < 0 ? "לפי הטלפון" : s.vol + "%", () -> slider("🔊 ווליום הצלצול", range(5, 100, 5), s.vol < 0 ? 85 : s.vol, x -> x + "%",
                    "לפי הווליום של הטלפון", s.vol < 0, x -> edit(i, t -> t.vol = x == 0 ? -1 : x), null));
            row(c, "🛑 איך מכבים", STOP[s.stop], () -> pick("🛑 כיבוי בשלב " + (i + 1), STOP, s.stop, x -> edit(i, t -> t.stop = x)));
            LinearLayout bar = new LinearLayout(this); bar.setGravity(Gravity.CENTER); bar.setPadding(0, Ui.dp(this, 8), 0, 0);
            if (i > 0) mini(bar, "⬆️ למעלה", v -> { List<St> M = stages(this); St x = M.remove(i); M.add(i - 1, x); save(this, M); build(); });
            if (i < L0.size() - 1) mini(bar, "⬇️ למטה", v -> { List<St> M = stages(this); St x = M.remove(i); M.add(i + 1, x); save(this, M); build(); });
            if (L0.size() < MAX_STAGES) mini(bar, "📄 שכפל", v -> { List<St> M = stages(this); M.add(i + 1, M.get(i).copy()); save(this, M); build(); });
            if (L0.size() > 1) mini(bar, "🗑️ מחק", v -> Ui.dialog(this).setTitle("למחוק את שלב " + (i + 1) + "?").setPositiveButton("🗑️ מחק", (d, w) -> {
                List<St> M = stages(this); if (M.size() > 1) { M.remove(i); save(this, M); OPEN.clear(); } build(); }).setNegativeButton("ביטול", null).show());
            c.addView(bar);
        }

        static String speedName(int x) { return x + "%" + (x == 100 ? " (רגיל)" : x < 100 ? " (איטי)" : " (מהיר)"); }

        private void mini(LinearLayout bar, String s, View.OnClickListener l) {
            TextView t = Ui.text(this, s, 13, Ui.PRI, true); t.setGravity(Gravity.CENTER);
            t.setBackground(Ui.round(Ui.SOFT, Ui.dp(this, 12))); t.setPadding(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8));
            t.setOnClickListener(l);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1); lp.setMargins(Ui.dp(this, 3), 0, Ui.dp(this, 3), 0);
            bar.addView(t, lp);
        }

        interface Ed { void on(St s); }
        private void edit(int i, Ed e) { List<St> M = stages(this); if (i < M.size()) { e.on(M.get(i)); save(this, M); } build(); }

        /** שורת הגדרה: שם + הערך הנוכחי, לחיצה = בחירה */
        private void row(LinearLayout parent, String name, String value, Runnable click) {
            LinearLayout r = new LinearLayout(this); r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(0, Ui.dp(this, 11), 0, Ui.dp(this, 11));
            r.addView(Ui.text(this, name, 15, Ui.INK, true), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            TextView v = Ui.text(this, value + "  ‹", 15, Ui.PRI, true); r.addView(v);
            r.setOnClickListener(x -> click.run());
            parent.addView(r); parent.addView(Ui.divider(this));
        }

        interface Pick { void on(int i); }
        interface Fmt { String of(int v); }
        private void pick(String title, String[] items, int cur, Pick done) {
            Ui.dialog(this).setTitle(title).setSingleChoiceItems(items, cur, (d, i) -> { d.dismiss(); done.on(i); build(); })
                    .setNegativeButton("סגור", null).show();
        }

        /** פס גרירה על רשימת ערכים, עם − / +; extra = מתג נוסף ("עד שמכבים" / "לפי הטלפון") שנשמר כ-0; preview – בעזיבת הפס */
        private void slider(String title, int[] vals, int cur, Fmt fmt, String extra, boolean extraOn, Pick done, Pick preview) {
            int idx = 0, best = Integer.MAX_VALUE;
            for (int i = 0; i < vals.length; i++) if (Math.abs(vals[i] - cur) < best) { best = Math.abs(vals[i] - cur); idx = i; }
            LinearLayout v = new LinearLayout(this); v.setOrientation(LinearLayout.VERTICAL); v.setPadding(Ui.dp(this, 22), Ui.dp(this, 14), Ui.dp(this, 22), Ui.dp(this, 6));
            final TextView val = Ui.text(this, fmt.of(vals[idx]), 26, Ui.INK, true); val.setGravity(Gravity.CENTER); v.addView(val);
            final SeekBar sb = new SeekBar(this); sb.setMax(vals.length - 1); sb.setProgress(idx); sb.setPadding(Ui.dp(this, 8), Ui.dp(this, 18), Ui.dp(this, 8), Ui.dp(this, 18));
            v.addView(sb);
            LinearLayout pm = new LinearLayout(this); pm.setGravity(Gravity.CENTER);
            mini(pm, "−", x -> sb.setProgress(Math.max(0, sb.getProgress() - 1)));
            mini(pm, "+", x -> sb.setProgress(Math.min(sb.getMax(), sb.getProgress() + 1)));
            v.addView(pm);
            final Switch ex = extra != null ? new Switch(this) : null;
            if (ex != null) {
                ex.setText(extra); ex.setTextSize(15); ex.setTextColor(Ui.INK); ex.setChecked(extraOn); ex.setPadding(0, Ui.dp(this, 14), 0, 0);
                sb.setEnabled(!extraOn); if (extraOn) val.setText(extra);
                ex.setOnCheckedChangeListener((b, on) -> { sb.setEnabled(!on); val.setText(on ? extra : fmt.of(vals[sb.getProgress()])); });
                v.addView(ex);
            }
            sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar s, int pr, boolean u) { val.setText(fmt.of(vals[pr])); if (!u && preview != null) preview.on(vals[pr]); }
                @Override public void onStartTrackingTouch(SeekBar s) {}
                @Override public void onStopTrackingTouch(SeekBar s) { if (preview != null) preview.on(vals[s.getProgress()]); }
            });
            Ui.dialog(this).setTitle(title).setView(v).setPositiveButton("💾 שמור", (d, w) -> {
                done.on(ex != null && ex.isChecked() ? 0 : vals[sb.getProgress()]);
                build();
            }).setNegativeButton("ביטול", null).setOnDismissListener(d -> { if (pv != null) pv.cancel(); }).show();
        }

        /** סוג רטט – כל בחירה מרטטת 3 שנ׳ לדוגמה; נשאר פתוח עד "סגור" */
        private void pickVib(int i) {
            St s = stages(this).get(i);
            Ui.dialog(this).setTitle("📳 סוג רטט (נוגעים – מרגישים)").setSingleChoiceItems(VIB, s.vib, (d, x) -> {
                List<St> M = stages(this); M.get(i).vib = x; save(this, M);
                vibrate(pv, x, x == 6 ? amp(35) : amp(M.get(i).pow), M.get(i).speed, true);
                h.removeCallbacksAndMessages(null); h.postDelayed(() -> pv.cancel(), 3000);
            }).setPositiveButton("סגור", null).setOnDismissListener(d -> { pv.cancel(); build(); }).show();
        }

        private String soundName(String s) {
            if ("none".equals(s)) return "בלי – רק רטט";
            try {
                Uri u = s.isEmpty() ? RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) : Uri.parse(s);
                String n = RingtoneManager.getRingtone(this, u).getTitle(this);
                return n.length() > 22 ? n.substring(0, 22) + "…" : n;
            } catch (Exception e) { return "צליל השעון"; }
        }

        private void pickSound(int i) {
            sndFor = i;
            String s = stages(this).get(i).snd;
            Intent in = new Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                    .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM | RingtoneManager.TYPE_RINGTONE)
                    .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "🎵 צליל לשלב " + (i + 1))
                    .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
                    .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, false)
                    .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, "none".equals(s) || s.isEmpty() ? RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) : Uri.parse(s));
            try { startActivityForResult(in, 41); } catch (Exception ignored) {}
        }

        private EditText field(LinearLayout parent, String hint) {
            EditText e = new EditText(this);
            e.setHint(hint); e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
            e.setTextColor(Ui.INK); e.setHintTextColor(Ui.MUTED); e.setTextSize(18);
            parent.addView(e);
            return e;
        }

        private void pickTime() {
            SharedPreferences p = sp(this);
            new android.app.TimePickerDialog(this, Ui.dark(this) ? android.R.style.Theme_DeviceDefault_Dialog_Alert : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert,
                    (tp, hh, mm) -> { p.edit().putInt("alH", hh).putInt("alM", mm).putBoolean("alOn", true).apply(); after(); },
                    p.getInt("alH", 7), p.getInt("alM", 0), true).show();
        }

        private void after() { schedule(this); build(); }

        private void open(String action) {
            try { startActivity(new Intent(action, Uri.parse("package:" + getPackageName()))); }
            catch (Exception e) {
                try { startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))); } catch (Exception ignored) {}
            }
        }
    }
}
