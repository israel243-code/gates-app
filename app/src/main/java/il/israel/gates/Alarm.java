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
import android.widget.CheckBox;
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
    /** 14/12: כמה דרכי כיבוי מסומנות = כולן לפי הסדר הזה (או "מספיק אחת") */
    static final int[] ORDER = {ST_MATH, ST_SHAKE, ST_HOLD, ST_CODE, ST_FP, ST_BTN};
    static final int[] STOP_IDS = {ST_NONE, ST_BTN, ST_HOLD, ST_CODE, ST_FP, ST_MATH, ST_SHAKE};

    static SharedPreferences sp(Context c) { return c.getSharedPreferences("gates", Context.MODE_PRIVATE); }
    static boolean hasCode(Context c) { return sp(c).getString("alHash", null) != null; }

    // ------------------------------------------------------------------ שלב
    static final class St {
        // sec 0 = עד שמכבים (עד שעה); vol -1 = לפי הטלפון; vm / sm = סימון (ביט לכל סוג רטט / דרך כיבוי); any = מספיק דרך אחת
        int sec = 60, vm = 1 << 1, pow = 100, speed = 100, vol = 85, sm = 1 << ST_CODE; boolean any = false;
        String snd = "none"; // "none" = בלי; אחרת רשימה (שורה לכל צליל): "" = צליל השעון של הטלפון, אחרת כתובת צליל
        JSONObject json() {
            JSONObject o = new JSONObject();
            try { o.put("sec", sec).put("vm", vm).put("pow", pow).put("speed", speed).put("vol", vol).put("sm", sm).put("any", any).put("snd", snd); } catch (Exception ignored) {}
            return o;
        }
        static St of(JSONObject o) {
            St s = new St();
            s.sec = o.optInt("sec", 60); s.pow = o.optInt("pow", 100); s.speed = o.optInt("speed", 100);
            s.vm = o.has("vm") ? o.optInt("vm") : 1 << Math.min(VIB.length - 1, o.optInt("vib", 1)); // מהגרסה הקודמת (בחירה אחת)
            s.vm &= (1 << VIB.length) - 1; if (s.vm == 0) s.vm = 1 << 1;
            if (o.has("sm")) s.sm = o.optInt("sm"); else { int st = Math.min(STOP.length - 1, o.optInt("stop", ST_CODE)); s.sm = st == ST_BOTH ? (1 << ST_CODE) | (1 << ST_FP) : 1 << st; }
            s.sm &= ~(1 << ST_BOTH); if (s.sm == 0) s.sm = 1 << ST_BTN;
            s.any = o.optBoolean("any", false);
            s.vol = o.optInt("vol", 85); s.snd = o.optString("snd", "none");
            return s;
        }
        St copy() { return of(json()); }
        List<Integer> vibs() { List<Integer> L = new ArrayList<>(); for (int i = 0; i < VIB.length; i++) if ((vm & (1 << i)) != 0) L.add(i); return L; }
        List<String> snds() { List<String> L = new ArrayList<>(); if (!"none".equals(snd)) for (String x : snd.split("\n", -1)) if (!L.contains(x)) L.add(x); return L; }
        boolean sound() { return !"none".equals(snd); }
        boolean locked() { return (sm & (1 << ST_NONE)) != 0; }
        int nStops() { return Integer.bitCount(sm); }
    }

    static List<St> stages(Context c) {
        List<St> L = new ArrayList<>();
        try { JSONArray a = new JSONArray(sp(c).getString("alStages", "")); for (int i = 0; i < a.length(); i++) L.add(St.of(a.getJSONObject(i))); } catch (Exception ignored) {}
        SharedPreferences p = sp(c);
        if (L.isEmpty() && p.contains("al1Sec") || L.isEmpty() && p.contains("al1Stop")) { // הגדרות מהגרסה הקודמת (שני שלבים קבועים)
            int[] stp = {ST_NONE, ST_BTN, ST_CODE, ST_FP, ST_BOTH}, pw = {30, 65, 100};
            St a = new St(); a.sec = p.getInt("al1Sec", 60); a.vm = 1 << Math.min(VIB.length - 1, p.getInt("al1Vib", 1)); a.pow = pw[Math.min(2, p.getInt("al1Pow", 2))];
            a.sm = stopMask(stp[Math.min(4, p.getInt("al1Stop", 2))]); a.snd = "none";
            St b = new St(); b.sec = p.getInt("al2Min", 10) * 60; b.vm = 1 << Math.min(VIB.length - 1, p.getInt("al2Vib", 0)); b.pow = pw[Math.min(2, p.getInt("al2Pow", 2))];
            b.sm = stopMask(stp[Math.min(4, p.getInt("al2Stop", 1))]); b.snd = p.getString("alSound", ""); b.vol = p.getInt("alVol", 85);
            L.add(a); L.add(b); save(c, L);
            p.edit().putInt("alRounds", p.getBoolean("alAgain", false) ? 3 : 1).putInt("alRampSec", p.getBoolean("alRamp", true) ? 30 : 0)
                    .remove("al1Sec").remove("al1Stop").apply();
        }
        if (L.isEmpty()) { // ברירת המחדל
            St a = new St(); a.sec = 60; a.vm = 1 << 1; a.pow = 100; a.sm = 1 << ST_CODE; a.snd = "none";
            St b = new St(); b.sec = 600; b.vm = 1; b.pow = 100; b.sm = 1 << ST_BTN; b.snd = ""; b.vol = 85;
            L.add(a); L.add(b);
        }
        return L;
    }
    static void save(Context c, List<St> L) {
        JSONArray a = new JSONArray(); for (St s : L) a.put(s.json());
        sp(c).edit().putString("alStages", a.toString()).apply();
    }

    static int stopMask(int st) { return st == ST_BOTH ? (1 << ST_CODE) | (1 << ST_FP) : 1 << st; }
    /** 14/12 (הבעלים): כמה דקות אחרי הכיבוי – "האם התעוררת?" ברטט, אישור בטביעת אצבע; 0 = כבוי */
    static int chkMin(Context c) { return sp(c).getInt("alChk", 5); }
    /** לא אישרת תוך X דק׳ – השעון מתחיל מחדש; 0 = ממשיך לרטוט (עד שעה) */
    static int chkRe(Context c) { return sp(c).getInt("alChkRe", 3); }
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
        Widgets.clock(c); // 📲 28/12: ווידג'ט השעון המעורר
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

    private static PendingIntent chkPi(Context c, boolean test) {
        return PendingIntent.getBroadcast(c, 7709, new Intent(c, Receiver.class).putExtra("chk", true).putExtra("test", test),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
    /** אחרי כיבוי: "האם התעוררת?" בעוד chkMin דק׳ (בבדיקה – 15 שנ׳) */
    static void scheduleCheck(Context c, boolean test) {
        int m = chkMin(c); if (m <= 0) return;
        long at = System.currentTimeMillis() + (test ? 15_000L : m * 60_000L);
        AlarmManager am = c.getSystemService(AlarmManager.class);
        try { am.setAlarmClock(new AlarmManager.AlarmClockInfo(at, showPi(c)), chkPi(c, test)); }
        catch (Exception e) { try { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, chkPi(c, test)); } catch (Exception ignored) {} }
        LocalEngine.log("⏰ שעון מעורר – \"האם התעוררת?\" בעוד " + (test ? "15 שנ׳" : m + " דק׳"));
    }

    /** ⏰ 18/12 (הבעלים: "שלחיצה על שעון מעורר תפתח את שלי ולא את של הפלאפון"): לחיצה על השעון בשורת המצב / במסך הנעילה – המסך שלנו */
    static PendingIntent showPi(Context c) { return PendingIntent.getActivity(c, 7703, new Intent(c, SetActivity.class), PendingIntent.FLAG_IMMUTABLE); }

    static void testSoon(Context c) {
        AlarmManager am = c.getSystemService(AlarmManager.class);
        try { am.setAlarmClock(new AlarmManager.AlarmClockInfo(System.currentTimeMillis() + 5000, showPi(c)), firePi(c, true)); }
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

    static String vibName(St s) {
        List<Integer> v = s.vibs();
        if (v.size() > 2) return v.size() + " סוגים מתחלפים";
        StringBuilder b = new StringBuilder(); for (int x : v) b.append(b.length() > 0 ? " + " : "").append(VIB[x]); return b.toString();
    }
    static String stopName(St s) {
        if (s.locked()) return STOP[ST_NONE];
        StringBuilder b = new StringBuilder();
        for (int o : ORDER) if ((s.sm & (1 << o)) != 0) b.append(b.length() > 0 ? (s.any ? " או " : " ואז ") : "").append(STOP[o]);
        return b.toString();
    }
    static String stLine(St s) {
        return dur(s.sec) + " · " + (s.sound() ? "רטט וצלצול" : "רטט") + " · " + stopName(s);
    }
    /** תיאור קצר של כל התהליך */
    static String summary(Context c) {
        StringBuilder b = new StringBuilder();
        if (preMin(c) > 0) b.append("התראה ").append(preMin(c)).append(" דק׳ לפני\n");
        if (lockSec(c) > 0) b.append("ב-").append(dur(lockSec(c))).append(" הראשונות אי אפשר לכבות\n");
        List<St> L = stages(c);
        for (int i = 0; i < L.size(); i++) b.append(i + 1).append(".  ").append(stLine(L.get(i))).append(i < L.size() - 1 ? "\n" : "");
        if (rounds(c) > 1) b.append("\nלא כיבית – מתחיל שוב, עד ").append(rounds(c)).append(" סבבים");
        if (chkMin(c) > 0) b.append("\nאחרי הכיבוי: בעוד ").append(chkMin(c)).append(" דק׳ \"האם התעוררת?\" – אישור בטביעת אצבע");
        return b.toString();
    }

    // ------------------------------------------------------------------ הפעלה
    public static class Receiver extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent i) {
            if (i.getBooleanExtra("pre", false)) { long t = next(c); if (t > 0 && t - System.currentTimeMillis() < (preMin(c) + 2) * 60_000L) preShow(c, t); return; }
            boolean test = i.getBooleanExtra("test", false);
            if (i.getBooleanExtra("chk", false)) {
                try { c.startForegroundService(new Intent(c, RingService.class).putExtra("test", test).putExtra("chk", true)); }
                catch (Exception e) { LocalEngine.log("⏰ האם התעוררת – ההפעלה נכשלה: " + e.getMessage()); }
                return;
            }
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
        static volatile boolean visible = false, test = false, check = false; // check = "האם התעוררת?"
        static volatile long stageEnd = 0, lockUntil = 0, stageStart = 0;
        static volatile int doneMask = 0; // דרכי הכיבוי שכבר בוצעו בשלב (כשצריך כמה)
        private final Handler h = new Handler(Looper.getMainLooper());
        private Vibrator vib; private MediaPlayer mp; private String mpSnd = null; private PowerManager.WakeLock wl;
        private int volBefore = -1, round = 0, vibNow = 0, vibIdx = 0, sndIdx = 0; private long growStart = 0; private List<St> L;

        static void stop(Context c, String why) {
            LocalEngine.log("⏰ שעון מעורר – נעצר (" + why + ")");
            stage = 0;
            c.stopService(new Intent(c, RingService.class));
        }
        /** השלב של "האם התעוררת?": רטט פעימות, אישור בטביעת אצבע (הקוד – גיבוי) */
        static St checkStage(Context c) {
            St s = new St(); s.vm = 1 << 1; s.pow = 100; s.speed = 100; s.sm = 1 << ST_FP; s.snd = "none";
            int re = chkRe(c); s.sec = re > 0 ? re * 60 : 0;
            return s;
        }

        @Override public IBinder onBind(Intent i) { return null; }

        @Override public int onStartCommand(Intent i, int f, int id) {
            if (stage != 0) return START_NOT_STICKY;
            test = i != null && i.getBooleanExtra("test", false);
            check = i != null && i.getBooleanExtra("chk", false);
            NotificationManager nm = getSystemService(NotificationManager.class);
            NotificationChannel ch = new NotificationChannel("alarm", "⏰ שעון מעורר", NotificationManager.IMPORTANCE_HIGH);
            ch.setSound(null, null); ch.enableVibration(false); ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC); ch.setBypassDnd(true);
            nm.createNotificationChannel(ch);
            PendingIntent full = PendingIntent.getActivity(this, 7704, ringIntent(this), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(this, "alarm").setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle(check ? "⏰ האם התעוררת?" : "⏰ בוקר טוב").setContentText(check ? "אישור בטביעת אצבע" : "השעון המעורר פועל")
                    .setCategory(Notification.CATEGORY_ALARM).setOngoing(true).setFullScreenIntent(full, true).setContentIntent(full).build();
            if (Build.VERSION.SDK_INT >= 34) startForeground(7705, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(7705, n);
            wl = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "gates:alarm");
            wl.acquire(10 * 3600_000L);
            vib = vibrator(this);
            if (check) { L = new ArrayList<>(); L.add(checkStage(this)); total = 1; lockUntil = 0; LocalEngine.log("⏰ שעון מעורר – האם התעוררת?"); }
            else { L = stages(this); total = L.size(); lockUntil = System.currentTimeMillis() + 1000L * (test ? Math.min(lockSec(this), 5) : lockSec(this)); }
            run(0);
            open();
            h.postDelayed(watch, 2500);
            return START_NOT_STICKY;
        }

        private void run(int idx) {
            h.removeCallbacks(grow); h.removeCallbacks(nextR); h.removeCallbacks(rotV); h.removeCallbacks(rotS);
            St s = L.get(idx); cur = s; stage = idx + 1; stageStart = System.currentTimeMillis(); doneMask = 0;
            long len = s.sec <= 0 ? 3600_000L : s.sec * 1000L;
            if (test) len = Math.min(len, check ? 40_000 : s.sound() ? 30_000 : 10_000);
            stageEnd = stageStart + len;
            if (!check) LocalEngine.log("⏰ שעון מעורר – שלב " + stage + " מתוך " + total);
            vibIdx = 0; startVib(s, s.vibs().get(0));
            if (s.vibs().size() > 1) h.postDelayed(rotV, 8000);
            sndIdx = 0;
            if (s.sound()) { playSound(s, s.snds().get(0)); if (s.snds().size() > 1) h.postDelayed(rotS, 30_000); } else stopSound();
            h.postDelayed(nextR, len);
        }

        /** כמה סוגי רטט מסומנים – מתחלפים כל 8 שנ׳; כמה צלילים – כל 30 שנ׳ */
        private void startVib(St s, int type) {
            vibNow = type; h.removeCallbacks(grow);
            vibrate(vib, type, type == 6 ? amp(15) : amp(s.pow), s.speed, true);
            if (type == 6) { growStart = System.currentTimeMillis(); h.postDelayed(grow, s.vibs().size() > 1 ? 1500 : 6000); }
        }
        private final Runnable rotV = new Runnable() { @Override public void run() {
            St s = cur; if (stage == 0 || s == null) return;
            List<Integer> v = s.vibs(); if (v.size() < 2) return;
            vibIdx = (vibIdx + 1) % v.size(); startVib(s, v.get(vibIdx));
            h.postDelayed(this, 8000);
        }};
        private final Runnable rotS = new Runnable() { @Override public void run() {
            St s = cur; if (stage == 0 || s == null) return;
            List<String> v = s.snds(); if (v.size() < 2) return;
            sndIdx = (sndIdx + 1) % v.size(); playSound(s, v.get(sndIdx));
            h.postDelayed(this, 30_000);
        }};

        private final Runnable nextR = () -> {
            if (stage == 0) return;
            if (check) { // לא אישר שהתעורר – השעון כולו מתחיל מחדש
                if (chkRe(this) <= 0) { stop(this, "האם התעוררת – בלי תשובה"); return; }
                LocalEngine.log("⏰ שעון מעורר – לא אישר שהתעורר, מתחיל מחדש");
                check = false; L = stages(this); total = L.size(); round = 0;
                lockUntil = System.currentTimeMillis() + 1000L * (test ? Math.min(lockSec(this), 5) : lockSec(this));
                run(0); return;
            }
            if (stage < total) { run(stage); return; }
            if (++round < rounds(this)) { run(0); return; }
            stop(this, "נגמר הזמן בלי כיבוי");
        };

        /** "מתחזק לאט": מ-15% עד העוצמה שנבחרה (לאורך השלב, ובשלב "עד שמכבים" – ב-2 דק׳) */
        private final Runnable grow = new Runnable() { @Override public void run() {
            St s = cur;
            if (stage == 0 || s == null || vibNow != 6) return;
            boolean rot = s.vibs().size() > 1;
            long span = rot ? 7000 : s.sec <= 0 ? 120_000 : Math.max(1, stageEnd - stageStart);
            float k = Math.min(1f, (System.currentTimeMillis() - growStart) / (float) span);
            vibrate(vib, 1, amp(Math.round(15 + (s.pow - 15) * k)), s.speed, true);
            if (k < 1) h.postDelayed(this, rot ? 1500 : 6000);
        }};

        /** מסך השעון יצא מהתצוגה (בית / אפליקציה אחרת) – פותחים שוב */
        private final Runnable watch = new Runnable() { @Override public void run() {
            if (stage == 0) return;
            if (!visible) open();
            h.postDelayed(this, 2500);
        }};

        private void open() { try { startActivity(ringIntent(this)); } catch (Exception ignored) {} }

        private void playSound(St s, String snd) {
            try {
                AudioManager am = getSystemService(AudioManager.class);
                if (s.vol > 0) {
                    int max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM);
                    if (volBefore < 0) volBefore = am.getStreamVolume(AudioManager.STREAM_ALARM);
                    am.setStreamVolume(AudioManager.STREAM_ALARM, Math.max(1, Math.round(max * s.vol / 100f)), 0);
                }
                if (mp != null && snd.equals(mpSnd)) return; // אותו צליל ממשיך לשלב הבא
                stopSound();
                Uri u = snd.isEmpty() ? RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) : Uri.parse(snd);
                if (u == null) u = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
                mp = new MediaPlayer(); mpSnd = snd;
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

    // ------------------------------------------------------------------ מסך הצלצול (14/12: עיצוב נקי יותר; כמה דרכי כיבוי ברצף / מספיקה אחת; "האם התעוררת?")
    public static class RingActivity extends Activity implements SensorEventListener {
        private static final int FG = Color.parseColor("#E2E8F0"), DIM = Color.parseColor("#94A3B8"), BAD = Color.parseColor("#F87171"), GOOD = Color.parseColor("#4ADE80");
        private final Handler h = new Handler(Looper.getMainLooper());
        private final StringBuilder code = new StringBuilder();
        private TextView dots, msg, clock, title, sub, task; private Button off, fp, hold; private LinearLayout pad, alt;
        private boolean fpFallback = false, fpBusy = false, sensorOn = false;
        private int lastStage = -1, lastStep = -1, chosen = -1, mathLeft = 0, mathAns = 0, shakes = 0;
        private long holdAt = 0, lastShake = 0;
        private SensorManager sm;

        @Override protected void onCreate(Bundle b) {
            super.onCreate(b);
            if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true); }
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
            int bg = Color.parseColor("#0B1220");
            getWindow().setStatusBarColor(bg); getWindow().setNavigationBarColor(bg);
            sm = getSystemService(SensorManager.class);
            LinearLayout root = new LinearLayout(this);
            root.setOrientation(LinearLayout.VERTICAL); root.setGravity(Gravity.CENTER_HORIZONTAL);
            root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
            root.setPadding(Ui.dp(this, 24), Ui.dp(this, 48), Ui.dp(this, 24), Ui.dp(this, 24));
            clock = Ui.text(this, "", 76, Color.WHITE, false); clock.setGravity(Gravity.CENTER); clock.setLetterSpacing(0.02f); root.addView(clock);
            sub = Ui.text(this, "", 14, DIM, false); sub.setGravity(Gravity.CENTER); root.addView(sub);
            title = Ui.text(this, "", 20, FG, true); title.setGravity(Gravity.CENTER); title.setPadding(0, Ui.dp(this, 28), 0, Ui.dp(this, 14)); root.addView(title);
            alt = new LinearLayout(this); alt.setGravity(Gravity.CENTER); alt.setPadding(0, 0, 0, Ui.dp(this, 10)); root.addView(alt);
            task = Ui.text(this, "", 30, Color.parseColor("#FDE68A"), true); task.setGravity(Gravity.CENTER); root.addView(task);
            dots = Ui.text(this, "", 26, Color.WHITE, true); dots.setGravity(Gravity.CENTER); dots.setMinHeight(Ui.dp(this, 40)); root.addView(dots);
            msg = Ui.text(this, "", 14, BAD, false); msg.setGravity(Gravity.CENTER); msg.setMinHeight(Ui.dp(this, 24)); root.addView(msg);
            pad = new LinearLayout(this); pad.setOrientation(LinearLayout.VERTICAL); root.addView(pad);
            String[] keys = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "⌫", "0", "✓"};
            for (int r = 0; r < 4; r++) {
                LinearLayout row = new LinearLayout(this); row.setLayoutDirection(View.LAYOUT_DIRECTION_LTR); row.setGravity(Gravity.CENTER);
                for (int k = 0; k < 3; k++) {
                    final String s = keys[r * 3 + k];
                    Button bt = new Button(this); bt.setText(s); bt.setTextSize(24); bt.setTextColor(Color.WHITE); bt.setAllCaps(false);
                    bt.setBackground(Ui.round(Color.parseColor(s.equals("✓") ? "#3B82F6" : "#162033"), Ui.dp(this, 36)));
                    bt.setStateListAnimator(null);
                    bt.setOnClickListener(v -> key(s));
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(this, 70), Ui.dp(this, 70)); lp.setMargins(Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 10), Ui.dp(this, 6));
                    row.addView(bt, lp);
                }
                pad.addView(row);
            }
            fp = big(root, "טביעת אצבע", "#6D28D9"); fp.setOnClickListener(v -> finger());
            off = big(root, "כבה את השעון", "#15803D"); off.setOnClickListener(v -> { if (step() == ST_BTN) pass(ST_BTN); });
            hold = big(root, "החזק כדי לכבות", "#B45309");
            hold.setOnTouchListener((v, e) -> {
                if (e.getAction() == MotionEvent.ACTION_DOWN) holdAt = System.currentTimeMillis();
                else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) holdAt = 0;
                return true;
            });
            ScrollView sv = new ScrollView(this); sv.setBackgroundColor(bg); sv.setFillViewport(true); sv.addView(root); setContentView(sv);
            tick.run();
        }

        private Button big(LinearLayout root, String s, String color) {
            Button b = new Button(this); b.setText(s); b.setTextSize(19); b.setTextColor(Color.WHITE); b.setAllCaps(false);
            b.setBackground(Ui.round(Color.parseColor(color), Ui.dp(this, 28))); b.setStateListAnimator(null);
            b.setPadding(0, Ui.dp(this, 16), 0, Ui.dp(this, 16));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT); lp.setMargins(Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 12), 0);
            root.addView(b, lp);
            return b;
        }

        private void newMath() {
            Random r = new Random();
            int a = 12 + r.nextInt(18), b = 3 + r.nextInt(7), c = 10 + r.nextInt(90);
            mathAns = a * b + c;
            task.setText(a + " × " + b + " + " + c + " = ?");
        }

        /** הדרך הנוכחית לכבות (ST_NONE = אי אפשר עכשיו) */
        private int step() {
            St s = RingService.cur;
            if (RingService.stage == 0 || s == null || s.locked() || System.currentTimeMillis() < RingService.lockUntil) return ST_NONE;
            int rem = s.sm & ~RingService.doneMask;
            if (s.any && chosen >= 0 && (rem & (1 << chosen)) != 0) return chosen;
            for (int o : ORDER) if ((rem & (1 << o)) != 0) return o;
            return ST_NONE;
        }
        /** דרך אחת הושלמה: אם מספיקה אחת / זו האחרונה – כיבוי; אחרת עוברים לבאה */
        private void pass(int m) {
            St s = RingService.cur; if (s == null) return;
            RingService.doneMask |= 1 << m;
            if (s.any || (s.sm & ~RingService.doneMask) == 0) { done(STOP[m]); return; }
            code.setLength(0); dots.setText(""); mathAns = 0; shakes = 0; task.setText("");
            msg.setTextColor(GOOD); msg.setText("✓ " + STOP[m] + " – עכשיו הבא");
            if (step() == ST_FP && !fpFallback) h.postDelayed(this::finger, 400);
        }

        private String need(int m) {
            switch (m) {
                case ST_BTN: return "אפשר לכבות";
                case ST_HOLD: return "להחזיק את הכפתור " + holdSec(this) + " שנ׳";
                case ST_MATH: return "לפתור " + (mathLeft == 1 ? "תרגיל אחד" : mathLeft + " תרגילים");
                case ST_SHAKE: return "לנער את הטלפון  " + shakes + " / " + shakeN(this);
                case ST_FP: return fpFallback ? "להקיש את הקוד הסודי" : "לאשר בטביעת אצבע";
                case ST_CODE: return "להקיש את הקוד הסודי";
            }
            return "";
        }

        private final Runnable tick = new Runnable() { @Override public void run() {
            if (RingService.stage == 0) { finish(); return; }
            St s = RingService.cur;
            if (RingService.stage != lastStage) {
                lastStage = RingService.stage; lastStep = -1; chosen = -1; code.setLength(0); dots.setText(""); msg.setText("");
                mathLeft = mathN(RingActivity.this); shakes = 0; task.setText(""); mathAns = 0;
                alt.removeAllViews();
                if (s != null && s.any && s.nStops() > 1 && !s.locked()) for (int o : ORDER) if ((s.sm & (1 << o)) != 0) {
                    final int oo = o;
                    TextView t = Ui.text(RingActivity.this, STOP[o], 13, FG, false); t.setGravity(Gravity.CENTER);
                    t.setBackground(Ui.round(Color.parseColor("#162033"), Ui.dp(RingActivity.this, 14)));
                    t.setPadding(Ui.dp(RingActivity.this, 12), Ui.dp(RingActivity.this, 7), Ui.dp(RingActivity.this, 12), Ui.dp(RingActivity.this, 7));
                    t.setOnClickListener(v -> { chosen = oo; code.setLength(0); dots.setText(""); msg.setText(""); });
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT); lp.setMargins(Ui.dp(RingActivity.this, 4), 0, Ui.dp(RingActivity.this, 4), 0);
                    alt.addView(t, lp);
                }
            }
            int m = step();
            if (m == ST_FP && fpFallback && (RingService.doneMask & (1 << ST_CODE)) != 0) { pass(ST_FP); if (RingService.stage == 0) return; m = step(); } // הקוד כבר הוקש
            if (m != lastStep) {
                if (lastStep >= 0 && m != ST_MATH) { task.setText(""); mathAns = 0; }
                if (RingService.check && m == ST_FP && !fpFallback) h.postDelayed(RingActivity.this::finger, 600);
                lastStep = m;
            }
            for (int i = 0; i < alt.getChildCount(); i++) {
                int o = 0, n = -1; for (int x : ORDER) if (s != null && (s.sm & (1 << x)) != 0 && ++n == i) { o = x; break; }
                alt.getChildAt(i).setBackground(Ui.round(Color.parseColor(o == m ? "#334155" : "#162033"), Ui.dp(RingActivity.this, 14)));
            }
            Calendar k = Calendar.getInstance();
            clock.setText(String.format("%02d:%02d", k.get(Calendar.HOUR_OF_DAY), k.get(Calendar.MINUTE)));
            long now = System.currentTimeMillis();
            long left = Math.max(0, (RingService.stageEnd - now) / 1000);
            if (RingService.check) sub.setText(chkRe(RingActivity.this) > 0 ? "בלי אישור – השעון מתחיל שוב בעוד " + dur((int) Math.max(1, left)) : "");
            else sub.setText((RingService.total > 1 ? "שלב " + RingService.stage + " מתוך " + RingService.total : "")
                    + (s != null && s.sec > 0 && RingService.stage < RingService.total ? " · הבא בעוד " + dur((int) Math.max(1, left)) : ""));
            boolean math = m == ST_MATH;
            if (math && mathAns == 0) newMath();
            String t;
            if (now < RingService.lockUntil) t = "אפשר לכבות בעוד " + ((RingService.lockUntil - now) / 1000 + 1) + " שנ׳";
            else if (m == ST_NONE) t = "בשלב הזה אי אפשר לכבות";
            else {
                t = need(m);
                if (s != null && !s.any && s.nStops() > 1) t += "\n" + (Integer.bitCount(RingService.doneMask & s.sm) + 1) + " מתוך " + s.nStops();
            }
            title.setText(RingService.check ? "האם התעוררת?\n" + (m == ST_NONE ? "" : need(m)) : t);
            title.setTextSize(RingService.check ? 26 : 20);
            boolean wantCode = m == ST_CODE || (m == ST_FP && fpFallback);
            boolean pd = wantCode || math;
            pad.setVisibility(pd ? View.VISIBLE : View.GONE);
            dots.setVisibility(pd ? View.VISIBLE : View.GONE);
            fp.setVisibility(m == ST_FP && !fpFallback ? View.VISIBLE : View.GONE);
            fp.setText(RingService.check ? "כן, התעוררתי – טביעת אצבע" : "טביעת אצבע");
            off.setVisibility(m == ST_BTN ? View.VISIBLE : View.GONE);
            hold.setVisibility(m == ST_HOLD ? View.VISIBLE : View.GONE);
            if (m == ST_HOLD) {
                int needMs = holdSec(RingActivity.this) * 1000;
                if (holdAt > 0) {
                    long held = now - holdAt;
                    if (held >= needMs) { holdAt = 0; pass(ST_HOLD); if (RingService.stage == 0) return; }
                    else hold.setText((int) (held * 100 / needMs) + "%");
                } else hold.setText("החזק כדי לכבות");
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
                if (shakes >= shakeN(this) && step() == ST_SHAKE) pass(ST_SHAKE);
            }
        }
        @Override public void onAccuracyChanged(Sensor s, int a) {}

        private void key(String s) {
            msg.setText("");
            int m = step();
            if (s.equals("⌫")) { if (code.length() > 0) code.setLength(code.length() - 1); }
            else if (s.equals("✓")) {
                if (m == ST_MATH) {
                    boolean ok = code.toString().equals(String.valueOf(mathAns));
                    code.setLength(0); dots.setText("");
                    if (ok && --mathLeft <= 0) { pass(ST_MATH); return; }
                    msg.setTextColor(ok ? GOOD : BAD); msg.setText(ok ? "נכון" : "לא נכון – תרגיל חדש");
                    newMath(); return;
                }
                if (check(this, code.toString())) {
                    if (m == ST_CODE) { pass(ST_CODE); return; }
                    if (m == ST_FP) { RingService.doneMask |= 1 << ST_CODE; pass(ST_FP); return; }
                }
                code.setLength(0); msg.setTextColor(BAD); msg.setText("קוד שגוי");
            } else if (code.length() < 40) code.append(s);
            if (m == ST_MATH) { dots.setText(code.toString()); return; }
            StringBuilder d = new StringBuilder(); for (int i = 0; i < code.length(); i++) d.append("●");
            dots.setText(d.toString());
        }

        private void finger() {
            if (step() != ST_FP) return;
            if (Build.VERSION.SDK_INT < 28) { fpFallback = true; msg.setText("אין טביעת אצבע בטלפון – הקש את הקוד"); return; }
            if (fpBusy) return;
            fpBusy = true;
            try {
                BiometricPrompt.Builder b = new BiometricPrompt.Builder(this).setTitle(RingService.check ? "⏰ האם התעוררת?" : "⏰ כיבוי השעון").setSubtitle("טביעת אצבע")
                        .setNegativeButton("ביטול", getMainExecutor(), (d, w) -> fpBusy = false);
                if (Build.VERSION.SDK_INT >= 30) b.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG);
                b.build().authenticate(new CancellationSignal(), getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                    @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult r) { fpBusy = false; if (step() == ST_FP) pass(ST_FP); }
                    @Override public void onAuthenticationError(int code, CharSequence s) {
                        fpBusy = false;
                        if (code == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED || code == BiometricPrompt.BIOMETRIC_ERROR_CANCELED) return;
                        fpFallback = true; // אין חיישן / נחסם – הקוד במקום
                        msg.setTextColor(BAD); msg.setText("טביעת האצבע לא זמינה (" + s + ") – הקש את הקוד");
                    }
                    @Override public void onAuthenticationFailed() { msg.setTextColor(BAD); msg.setText("טביעת אצבע לא מוכרת"); }
                });
            } catch (Exception e) { fpBusy = false; fpFallback = true; msg.setText("טביעת האצבע לא זמינה – הקש את הקוד"); }
        }

        private void done(String why) {
            sensor(false);
            boolean wasCheck = RingService.check, t = RingService.test;
            RingService.stop(this, wasCheck ? "התעורר – " + why : why);
            if (!wasCheck) scheduleCheck(this, t); // בעוד כמה דקות: "האם התעוררת?"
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
                if (u != null && sndFor < L.size()) {
                    String x = u.toString(); addLib(x);
                    List<String> S = L.get(sndFor).snds(); if (!S.contains(x)) S.add(x);
                    L.get(sndFor).snd = String.join("\n", S); save(this, L);
                }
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
            LinearLayout hero = Ui.hero(this, "שעון מעורר", "שלבים של רטט וצלצול");
            TextView back = Ui.text(this, "→ חזרה", 16, Color.WHITE, true); back.setPadding(0, 0, 0, Ui.dp(this, 12));
            back.setOnClickListener(v -> finish()); hero.addView(back, 0); root.addView(hero);

            // --- הקוד ---
            boolean hc = hasCode(this);
            LinearLayout kc = fold(root, "code", hc ? "קוד סודי · מוגדר" : "קודם – קוד סודי", !hc);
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
            LinearLayout tc = fold(root, "when", "מתי · " + String.format("%02d:%02d", p.getInt("alH", 7), p.getInt("alM", 0)) + (p.getBoolean("alOn", false) ? "" : " · כבוי"), true);
            TextView bigT = Ui.text(this, String.format("%02d:%02d", p.getInt("alH", 7), p.getInt("alM", 0)), 48, Ui.INK, true);
            bigT.setGravity(Gravity.CENTER); tc.addView(bigT);
            bigT.setOnClickListener(v -> pickTime());
            Ui.button(this, tc, "שנה שעה", false, v -> pickTime());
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
            LinearLayout sc = Ui.card(this, root, "מה יקרה");
            TextView sum = Ui.text(this, summary(this), 14, Ui.MUTED, false); sum.setLineSpacing(Ui.dp(this, 4), 1f); sc.addView(sum);

            // --- השלבים ---
            final List<St> L = stages(this);
            for (int i = 0; i < L.size(); i++) stageCard(root, L, i);
            if (L.size() < MAX_STAGES) Ui.button(this, root, "+ הוסף שלב", false, v -> {
                List<St> M = stages(this); St n = M.get(M.size() - 1).copy(); M.add(n); save(this, M);
                OPEN.put("st" + (M.size() - 1), true); build();
            });

            // --- כללי ---
            LinearLayout wc = fold(root, "chk", "האם התעוררת? · " + (chkMin(this) > 0 ? chkMin(this) + " דק׳ אחרי הכיבוי" : "כבוי"), false);
            Ui.note(this, wc, "כמה דקות אחרי שכיבית – רטט ושאלה \"האם התעוררת?\". מאשרים בטביעת אצבע (אם החיישן לא זמין – בקוד).");
            row(wc, "מתי לשאול", chkMin(this) > 0 ? chkMin(this) + " דק׳ אחרי הכיבוי" : "כבוי",
                    () -> slider("האם התעוררת? – כמה זמן אחרי הכיבוי", range(0, 30, 1), chkMin(this), x -> x == 0 ? "כבוי" : x + " דק׳ אחרי", null, false, x -> sp(this).edit().putInt("alChk", x).apply(), null));
            if (chkMin(this) > 0) row(wc, "אם לא אישרת", chkRe(this) > 0 ? "השעון מתחיל שוב אחרי " + chkRe(this) + " דק׳" : "ממשיך לרטוט",
                    () -> slider("לא אישרת – השעון כולו מתחיל שוב אחרי", range(0, 15, 1), chkRe(this), x -> x == 0 ? "לא – רק ממשיך לרטוט" : x + " דק׳", null, false, x -> sp(this).edit().putInt("alChkRe", x).apply(), null));

            LinearLayout gc = fold(root, "gen", "כללי · התראה " + (preMin(this) > 0 ? preMin(this) + " דק׳ לפני" : "כבויה") + " · " + (rounds(this) == 1 ? "סבב אחד" : rounds(this) + " סבבים"), false);
            row(gc, "התראה צפה לפני", preMin(this) > 0 ? preMin(this) + " דק׳ לפני" : "כבויה",
                    () -> slider("🔔 התראה לפני הצלצול (במסך הבית ובנעילה)", range(0, 120, 5), preMin(this), x -> x == 0 ? "כבויה" : x + " דק׳ לפני", null, false, x -> { sp(this).edit().putInt("alPre", x).apply(); schedule(this); }, null));
            row(gc, "ממתי אפשר לכבות", lockSec(this) == 0 ? "מההתחלה" : "אחרי " + dur(lockSec(this)),
                    () -> slider("🔒 זמן מההתחלה שבו שום דרך לא מכבה", durVals(0), lockSec(this), x -> x == 0 ? "מההתחלה" : "אחרי " + dur(x), null, false, x -> sp(this).edit().putInt("alLock", x).apply(), null));
            row(gc, "סבבים", rounds(this) == 1 ? "סבב אחד" : rounds(this) + " סבבים",
                    () -> slider("🔁 לא כיבית עד סוף השלב האחרון – מתחיל שוב משלב 1", range(1, 10, 1), rounds(this), x -> x == 1 ? "סבב אחד ונעצר" : x + " סבבים", null, false, x -> sp(this).edit().putInt("alRounds", x).apply(), null));
            row(gc, "הצליל עולה בהדרגה", rampSec(this) == 0 ? "לא – מיד חזק" : "ב-" + dur(rampSec(this)),
                    () -> slider("📈 הצלצול עולה בהדרגה", range(0, 180, 5), rampSec(this), x -> x == 0 ? "לא – מיד בעוצמה מלאה" : "ב-" + dur(x), null, false, x -> sp(this).edit().putInt("alRampSec", x).apply(), null));
            Ui.button(this, gc, "הצג את ההתראה לדוגמה", false, v -> preShow(this, System.currentTimeMillis() + Math.max(1, preMin(this)) * 60_000L));

            LinearLayout oc = fold(root, "stopset", "הגדרות הכיבוי · " + mathN(this) + " תרגילים · " + shakeN(this) + " נענועים · " + holdSec(this) + " שנ׳", false);
            row(oc, "תרגילי חשבון", mathN(this) + (mathN(this) == 1 ? " תרגיל" : " תרגילים"),
                    () -> slider("🧮 כמה תרגילים לפתור ברצף", range(1, 10, 1), mathN(this), x -> x + (x == 1 ? " תרגיל" : " תרגילים"), null, false, x -> sp(this).edit().putInt("alMathN", x).apply(), null));
            row(oc, "ניעור", shakeN(this) + " נענועים",
                    () -> slider("📱 כמה נענועים חזקים", range(10, 150, 5), shakeN(this), x -> x + " נענועים", null, false, x -> sp(this).edit().putInt("alShakeN", x).apply(), null));
            row(oc, "לחיצה ארוכה", holdSec(this) + " שנ׳",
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
            LinearLayout pc = fold(root, "perm", "הרשאות · " + ok + " מתוך 5" + (ok == 5 ? " ✓" : ""), ok < 5);
            Ui.step(this, pc, 1, exact, "שעון מדויק", "כדי שיתחיל בדיוק בזמן", "פתח", v -> open(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM));
            Ui.step(this, pc, 2, nt, "התראות", "בלי זה המסך וההתראה לפני לא מופיעים", "אפשר", v -> requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 4));
            Ui.step(this, pc, 3, fs, "מסך מלא מעל הנעילה", "המסך של השעון נפתח על מסך כבוי", "פתח", v -> open("android.settings.MANAGE_APP_USE_FULL_SCREEN_INTENT"));
            Ui.step(this, pc, 4, ov, "הצגה מעל אפליקציות", "כדי שיציאה מהמסך תחזיר אותו מיד", "פתח", v -> open(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
            Ui.step(this, pc, 5, batt, "בלי חיסכון סוללה", "אחרת הטלפון עלול לעצור את השעון בלילה", "פתח", v -> open(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS));
            if (Build.MANUFACTURER.toLowerCase().matches(".*(xiaomi|redmi|poco).*"))
                Ui.note(this, pc, "בשיאומי: בהגדרות האפליקציה ← \"הרשאות נוספות\" ← להדליק \"הצגת חלונות קופצים בזמן ריצה ברקע\" ו\"הצגה במסך הנעילה\"; ובהתראות ← \"⏰ לפני השעון המעורר\" ← \"התראות צפות\".");

            LinearLayout xc = fold(root, "test", "בדיקה", false);
            Ui.note(this, xc, "בעוד 5 שניות, עם כל ההגדרות שלך אבל בקיצור: כל שלב עד 10 שנ׳ (עם צלצול – עד 30), נעילה עד 5 שנ׳.");
            Ui.button(this, xc, "נסה עכשיו", false, v -> { testSoon(this); Ui.note(this, xc, "⏳ מתחיל בעוד 5 שניות – אפשר לכבות את המסך"); });
            Ui.note(this, xc, "חשוב לדעת: כיבוי של הטלפון כולו או \"עצירה בכוח\" של האפליקציה בהגדרות כן יעצרו את השעון – את זה אנדרואיד לא מאפשר לחסום.");
            show(sv);
        }

        /** כרטיס של שלב אחד */
        private void stageCard(LinearLayout root, List<St> L0, final int i) {
            final St s = L0.get(i);
            LinearLayout c = fold(root, "st" + i, "שלב " + (i + 1) + " · " + stLine(s), false);
            row(c, "אורך", dur(s.sec), () -> slider("אורך שלב " + (i + 1), durVals(5), s.sec <= 0 ? 600 : s.sec, Alarm::dur, "עד שמכבים (עד שעה)", s.sec <= 0,
                    x -> edit(i, t -> t.sec = x), null));
            row(c, "רטט", vibName(s), () -> pickVib(i));
            row(c, "עוצמת רטט", s.pow + "%", () -> slider("עוצמת הרטט", range(5, 100, 5), s.pow, x -> x + "%", null, false,
                    x -> edit(i, t -> t.pow = x), x -> { St q = stages(this).get(i); vibrate(pv, q.vibs().get(0), amp(x), q.speed, false); }));
            row(c, "קצב", speedName(s.speed), () -> slider("קצב הרטט", range(25, 300, 25), s.speed, SetActivity::speedName, null, false,
                    x -> edit(i, t -> t.speed = x),
                    x -> { St q = stages(this).get(i); vibrate(pv, q.vibs().get(0), amp(q.pow), x, true); h.removeCallbacksAndMessages(null); h.postDelayed(() -> pv.cancel(), 3000); }));
            row(c, "צליל", sndLine(s), () -> pickSounds(i));
            if (s.sound()) row(c, "ווליום", s.vol < 0 ? "לפי הטלפון" : s.vol + "%", () -> slider("ווליום הצלצול", range(5, 100, 5), s.vol < 0 ? 85 : s.vol, x -> x + "%",
                    "לפי הווליום של הטלפון", s.vol < 0, x -> edit(i, t -> t.vol = x == 0 ? -1 : x), null));
            row(c, "איך מכבים", stopName(s), () -> pickStops(i));
            LinearLayout bar = new LinearLayout(this); bar.setGravity(Gravity.CENTER); bar.setPadding(0, Ui.dp(this, 8), 0, 0);
            if (i > 0) mini(bar, "למעלה", v -> { List<St> M = stages(this); St x = M.remove(i); M.add(i - 1, x); save(this, M); build(); });
            if (i < L0.size() - 1) mini(bar, "למטה", v -> { List<St> M = stages(this); St x = M.remove(i); M.add(i + 1, x); save(this, M); build(); });
            if (L0.size() < MAX_STAGES) mini(bar, "שכפל", v -> { List<St> M = stages(this); M.add(i + 1, M.get(i).copy()); save(this, M); build(); });
            if (L0.size() > 1) mini(bar, "מחק", v -> Ui.dialog(this).setTitle("למחוק את שלב " + (i + 1) + "?").setPositiveButton("מחק", (d, w) -> {
                List<St> M = stages(this); if (M.size() > 1) { M.remove(i); save(this, M); OPEN.clear(); } build(); }).setNegativeButton("ביטול", null).show());
            c.addView(bar);
        }

        interface Multi { void on(int mask, boolean extra); }
        /** 14/12 (הבעלים: "סימון ולא רק בחירה"): רשימת תיבות סימון; ids[i] = הביט של כל שורה; only = שורה שסימונה מבטל את השאר;
         *  extra = מתג נוסף מתחת (למשל "מספיקה אחת"); tap = כשמסמנים שורה (רטט לדוגמה); neutral = כפתור שלישי */
        private void multi(String title, String note, String[] items, int[] ids, int mask, int only, String extra, boolean extraOn, Pick tap, Multi done,
                           String neutral, Runnable onNeutral) {
            LinearLayout v = new LinearLayout(this); v.setOrientation(LinearLayout.VERTICAL); v.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
            v.setPadding(Ui.dp(this, 20), Ui.dp(this, 8), Ui.dp(this, 20), Ui.dp(this, 4));
            if (note != null) { TextView n = Ui.text(this, note, 13, Ui.MUTED, false); n.setPadding(0, 0, 0, Ui.dp(this, 6)); v.addView(n); }
            final CheckBox[] cb = new CheckBox[items.length];
            for (int k = 0; k < items.length; k++) {
                final int kk = k;
                cb[k] = new CheckBox(this); cb[k].setText(items[k]); cb[k].setTextSize(16); cb[k].setTextColor(Ui.INK);
                cb[k].setChecked((mask & (1 << ids[k])) != 0); cb[k].setPadding(Ui.dp(this, 6), Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 10));
                cb[k].setOnCheckedChangeListener((b, on) -> {
                    if (on && ids[kk] == only) { for (CheckBox o : cb) if (o != null && o != b) o.setChecked(false); }
                    else if (on && only >= 0) { for (int j = 0; j < cb.length; j++) if (cb[j] != null && ids[j] == only) cb[j].setChecked(false); }
                    if (on && tap != null) tap.on(ids[kk]);
                });
                v.addView(cb[k]);
            }
            final Switch ex = extra != null ? new Switch(this) : null;
            if (ex != null) { ex.setText(extra); ex.setTextSize(15); ex.setTextColor(Ui.INK); ex.setChecked(extraOn); ex.setPadding(Ui.dp(this, 6), Ui.dp(this, 14), Ui.dp(this, 6), 0); v.addView(ex); }
            ScrollView sv = new ScrollView(this); sv.addView(v);
            android.app.AlertDialog.Builder d = Ui.dialog(this).setTitle(title).setView(sv).setPositiveButton("שמור", (x, w) -> {
                int m = 0; for (int k = 0; k < cb.length; k++) if (cb[k].isChecked()) m |= 1 << ids[k];
                done.on(m, ex != null && ex.isChecked()); build();
            }).setNegativeButton("ביטול", null).setOnDismissListener(x -> { if (pv != null) pv.cancel(); });
            if (neutral != null) d.setNeutralButton(neutral, (x, w) -> onNeutral.run());
            d.show();
        }

        /** סוגי רטט – אפשר כמה (מתחלפים כל 8 שנ׳); סימון = רטט לדוגמה */
        private void pickVib(int i) {
            St s = stages(this).get(i);
            int[] ids = new int[VIB.length]; for (int k = 0; k < ids.length; k++) ids[k] = k;
            multi("רטט בשלב " + (i + 1), "אפשר לסמן כמה – הם מתחלפים כל 8 שניות. סימון = רטט לדוגמה.", VIB, ids, s.vm, -1, null, false,
                    x -> { St q = stages(this).get(i); vibrate(pv, x, x == 6 ? amp(35) : amp(q.pow), q.speed, true); h.removeCallbacksAndMessages(null); h.postDelayed(() -> pv.cancel(), 3000); },
                    (m, e) -> { if (m != 0) edit(i, t -> t.vm = m); }, null, null);
        }

        /** דרכי כיבוי – אפשר כמה: כולן לפי הסדר, או מספיקה אחת */
        private void pickStops(int i) {
            St s = stages(this).get(i);
            String[] items = new String[STOP_IDS.length]; for (int k = 0; k < items.length; k++) items[k] = STOP[STOP_IDS[k]];
            multi("איך מכבים בשלב " + (i + 1), "אפשר לסמן כמה. רגיל – צריך את כולן, אחת אחרי השנייה.", items, STOP_IDS, s.sm, ST_NONE,
                    "מספיקה אחת מהן (בוחרים במסך)", s.any, null,
                    (m, e) -> { if (m != 0) edit(i, t -> { t.sm = m; t.any = e; }); }, null, null);
        }

        /** צלילים – אפשר כמה (מתחלפים כל 30 שנ׳); בלי סימון = רק רטט */
        private void pickSounds(int i) {
            St s = stages(this).get(i);
            List<String> lib = new ArrayList<>(); lib.add(""); for (String x : lib()) if (!lib.contains(x)) lib.add(x);
            for (String x : s.snds()) if (!lib.contains(x)) lib.add(x);
            if (lib.size() > 20) lib = lib.subList(0, 20);
            final List<String> F = lib;
            String[] items = new String[F.size()]; int[] ids = new int[F.size()]; int mask = 0;
            List<String> cur = s.snds();
            for (int k = 0; k < items.length; k++) { ids[k] = k; items[k] = F.get(k).isEmpty() ? "צליל השעון של הטלפון" : soundName(F.get(k)); if (cur.contains(F.get(k))) mask |= 1 << k; }
            multi("צליל בשלב " + (i + 1), "אפשר לסמן כמה – מתחלפים כל 30 שניות. בלי סימון = רק רטט.", items, ids, mask, -1, null, false, null,
                    (m, e) -> edit(i, t -> {
                        List<String> S = new ArrayList<>(); for (int k = 0; k < F.size(); k++) if ((m & (1 << k)) != 0) S.add(F.get(k));
                        t.snd = S.isEmpty() ? "none" : String.join("\n", S);
                    }), "+ צליל אחר…", () -> pickSound(i));
        }
        private String sndLine(St s) {
            List<String> S = s.snds();
            if (S.isEmpty()) return "בלי – רק רטט";
            return S.size() == 1 ? soundName(S.get(0)) : S.size() + " צלילים מתחלפים";
        }
        /** הצלילים שנבחרו פעם (כדי שאפשר יהיה לסמן / לבטל בלי לבחור שוב) */
        private List<String> lib() {
            List<String> L = new ArrayList<>();
            for (String x : sp(this).getString("alSndLib", "").split("\n")) if (!x.isEmpty() && !L.contains(x)) L.add(x);
            return L;
        }
        private void addLib(String u) {
            List<String> L = lib(); L.remove(u); L.add(0, u); while (L.size() > 15) L.remove(L.size() - 1);
            sp(this).edit().putString("alSndLib", String.join("\n", L)).apply();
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

        private String soundName(String s) {
            if ("none".equals(s)) return "בלי – רק רטט";
            if (s.isEmpty()) return "צליל השעון";
            try {
                Uri u = s.isEmpty() ? RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) : Uri.parse(s);
                String n = RingtoneManager.getRingtone(this, u).getTitle(this);
                return n.length() > 22 ? n.substring(0, 22) + "…" : n;
            } catch (Exception e) { return "צליל השעון"; }
        }

        private void pickSound(int i) {
            sndFor = i;
            Intent in = new Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                    .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM | RingtoneManager.TYPE_RINGTONE)
                    .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "צליל נוסף לשלב " + (i + 1))
                    .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                    .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, false);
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
