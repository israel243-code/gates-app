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
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Calendar;

/**
 * ⏰ שעון מעורר ברטט (13/12, הבעלים). שני שלבים, הכול מוגדר במסך ההגדרה:
 * שלב 1 – רטט בלבד (אורך, סוג, עוצמה, איך מכבים: ברירת מחדל דקה + קוד סודי ארוך);
 * שלב 2 – רטט + צלצול (אורך, סוג, עוצמה, צליל, ווליום, עלייה הדרגתית, איך מכבים: ברירת מחדל כפתור);
 * "ממתי אפשר לכבות" (נעילה מההתחלה), ומה קורה בסוף שלב 2 (נעצר / מתחיל שוב, עד 3 סבבים).
 * דרכי כיבוי: כפתור / קוד / טביעת אצבע / קוד + טביעת אצבע / אי אפשר. הקוד נשמר רק כגיבוב (SHA-256 + מלח).
 * טביעת אצבע שלא זמינה (אין חיישן / נחסם אחרי ניסיונות) → אפשר במקומה את הקוד.
 */
final class Alarm {
    private Alarm() {}
    static final int MIN_CODE = 6;
    static final String[] DAYS = {"א", "ב", "ג", "ד", "ה", "ו", "ש"};
    static final String[] VIB = {"רציף", "פעימות", "דופק לב", "מהיר", "גלים", "SOS", "מתחזק לאט"};
    static final String[] POW = {"חלש", "בינוני", "חזק"};
    static final int[] POW_A = {80, 170, 255};
    static final String[] STOP = {"אי אפשר לכבות", "כפתור", "קוד סודי", "טביעת אצבע", "קוד ואז טביעת אצבע"};
    static final int ST_NONE = 0, ST_BTN = 1, ST_CODE = 2, ST_FP = 3, ST_BOTH = 4;

    static SharedPreferences sp(Context c) { return c.getSharedPreferences("gates", Context.MODE_PRIVATE); }
    static boolean hasCode(Context c) { return sp(c).getString("alHash", null) != null; }

    /** ההגדרות (עם ברירות המחדל שהבעלים ביקש: דקה רטט + קוד, ואז צלצול + כפתור) */
    static int s1Sec(Context c) { return sp(c).getInt("al1Sec", 60); }
    static int s1Vib(Context c) { return sp(c).getInt("al1Vib", 1); }
    static int s1Pow(Context c) { return sp(c).getInt("al1Pow", 2); }
    static int s1Stop(Context c) { return sp(c).getInt("al1Stop", ST_CODE); }
    static int s2Min(Context c) { return sp(c).getInt("al2Min", 10); } // 0 = עד שמכבים (עד שעה)
    static int s2Vib(Context c) { return sp(c).getInt("al2Vib", 0); }
    static int s2Pow(Context c) { return sp(c).getInt("al2Pow", 2); }
    static int s2Stop(Context c) { return sp(c).getInt("al2Stop", ST_BTN); }
    static int vol(Context c) { return sp(c).getInt("alVol", 85); } // -1 = לפי הטלפון
    static boolean ramp(Context c) { return sp(c).getBoolean("alRamp", true); }
    static int lockSec(Context c) { return sp(c).getInt("alLock", 0); }
    static boolean again(Context c) { return sp(c).getBoolean("alAgain", false); }
    static String sound(Context c) { return sp(c).getString("alSound", ""); } // "" = צליל השעון של הטלפון, "none" = בלי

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
        if (sec < 60) return sec + " שנ׳";
        if (sec % 60 == 0) return sec == 60 ? "דקה" : (sec / 60) + " דק׳";
        return (sec / 60) + ":" + String.format("%02d", sec % 60) + " דק׳";
    }

    /** תבנית רטט: זמנים + עוצמות (0 = הפסקה) */
    static long[][] pattern(int type, int amp) {
        ArrayList<long[]> L = new ArrayList<>();
        switch (type) {
            case 0: L.add(new long[]{5000, amp}); break;
            case 2: L.add(new long[]{120, amp}); L.add(new long[]{110, 0}); L.add(new long[]{200, amp}); L.add(new long[]{750, 0}); break;
            case 3: L.add(new long[]{160, amp}); L.add(new long[]{110, 0}); break;
            case 4: for (int i = 0; i < 20; i++) L.add(new long[]{100, Math.max(1, Math.round(amp * (0.15f + 0.85f * (float) Math.sin(Math.PI * i / 19))))}); L.add(new long[]{300, 0}); break;
            case 5: for (int k = 0; k < 3; k++) for (int i = 0; i < 3; i++) { L.add(new long[]{k == 1 ? 500 : 150, amp}); L.add(new long[]{150, 0}); } L.add(new long[]{900, 0}); break;
            default: L.add(new long[]{900, amp}); L.add(new long[]{350, 0});
        }
        long[] t = new long[L.size()], a = new long[L.size()];
        for (int i = 0; i < L.size(); i++) { t[i] = L.get(i)[0]; a[i] = L.get(i)[1]; }
        return new long[][]{t, a};
    }

    static Vibrator vibrator(Context c) {
        return Build.VERSION.SDK_INT >= 31 ? c.getSystemService(VibratorManager.class).getDefaultVibrator() : c.getSystemService(Vibrator.class);
    }
    /** מתחיל רטט חוזר; repeat=false – פעם אחת (לתצוגה מקדימה) */
    static void vibrate(Vibrator v, int type, int amp, boolean repeat) {
        if (v == null) return;
        v.cancel();
        long[][] p = pattern(type, amp);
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

    /** קובע מחדש (אחרי שינוי / הפעלה של הטלפון / עדכון). מחזיר שגיאה בעברית או null */
    static String schedule(Context c) {
        AlarmManager am = c.getSystemService(AlarmManager.class);
        long t = next(c);
        am.cancel(firePi(c, false));
        if (t == 0) return null;
        if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) return "אין הרשאה לשעון מדויק (למטה)";
        try {
            PendingIntent show = PendingIntent.getActivity(c, 7703, new Intent(c, SetActivity.class), PendingIntent.FLAG_IMMUTABLE);
            am.setAlarmClock(new AlarmManager.AlarmClockInfo(t, show), firePi(c, false));
            return null;
        } catch (Exception e) { return "השעון לא נקבע: " + e.getMessage(); }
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

    /** תיאור קצר של כל התהליך */
    static String summary(Context c) {
        String l = lockSec(c) > 0 ? "🔒 " + dur(lockSec(c)) + " ראשונות אי אפשר לכבות בכלל\n" : "";
        return l + "1️⃣ " + dur(s1Sec(c)) + " רטט " + VIB[s1Vib(c)] + " בלבד · מכבים: " + STOP[s1Stop(c)]
                + "\n2️⃣ רטט " + VIB[s2Vib(c)] + " + " + ("none".equals(sound(c)) ? "בלי צליל" : "צלצול") + " · " + (s2Min(c) == 0 ? "עד שמכבים" : dur(s2Min(c) * 60))
                + " · מכבים: " + STOP[s2Stop(c)] + (again(c) ? "\n🔁 בסוף – מתחיל שוב (עד 3 סבבים)" : "");
    }

    // ------------------------------------------------------------------ הפעלה
    public static class Receiver extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent i) {
            boolean test = i.getBooleanExtra("test", false);
            LocalEngine.log("⏰ שעון מעורר" + (test ? " (בדיקה)" : "") + " – מתחיל");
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
        static volatile int stage = 0; // 0 = לא מצלצל, 1 = רטט בלבד, 2 = רטט + צלצול
        static volatile boolean visible = false, test = false;
        static volatile long stageEnd = 0, lockUntil = 0, stageStart = 0;
        private final Handler h = new Handler(Looper.getMainLooper());
        private Vibrator vib; private MediaPlayer mp; private PowerManager.WakeLock wl; private int volBefore = -1, round = 0;

        static void stop(Context c, String why) {
            LocalEngine.log("⏰ שעון מעורר – נעצר (" + why + ")");
            stage = 0;
            c.stopService(new Intent(c, RingService.class));
        }
        /** האם בשלב הנוכחי כבר מותר לכבות, ובאיזו דרך */
        static int method(Context c) {
            if (stage == 0 || System.currentTimeMillis() < lockUntil) return ST_NONE;
            return stage == 1 ? s1Stop(c) : s2Stop(c);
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
            wl.acquire(4 * 3600_000L);
            vib = vibrator(this);
            lockUntil = System.currentTimeMillis() + 1000L * (test ? Math.min(lockSec(this), 5) : lockSec(this));
            stage1();
            open();
            h.postDelayed(watch, 2500);
            return START_NOT_STICKY;
        }

        private void stage1() {
            stage = 1; stageStart = System.currentTimeMillis();
            long len = 1000L * (test ? Math.min(s1Sec(this), 10) : s1Sec(this));
            stageEnd = stageStart + len;
            vibrate(vib, s1Vib(this) == 6 ? 1 : s1Vib(this), s1Vib(this) == 6 ? POW_A[0] : POW_A[s1Pow(this)], true);
            if (s1Vib(this) == 6) h.postDelayed(grow, 8000);
            h.postDelayed(this::stage2, len);
        }

        /** "מתחזק לאט": מחליש בהתחלה ומחזק עד העוצמה שנבחרה בסוף השלב */
        private final Runnable grow = new Runnable() { @Override public void run() {
            if (stage == 0) return;
            int type = stage == 1 ? s1Vib(RingService.this) : s2Vib(RingService.this);
            if (type != 6) return;
            int top = POW_A[stage == 1 ? s1Pow(RingService.this) : s2Pow(RingService.this)];
            float k = Math.min(1f, (System.currentTimeMillis() - stageStart) / (float) Math.max(1, stageEnd - stageStart));
            vibrate(vib, 1, Math.round(POW_A[0] + (top - POW_A[0]) * k), true);
            h.postDelayed(this, 8000);
        }};

        /** מסך השעון יצא מהתצוגה (בית / אפליקציה אחרת) – פותחים שוב */
        private final Runnable watch = new Runnable() { @Override public void run() {
            if (stage == 0) return;
            if (!visible) open();
            h.postDelayed(this, 2500);
        }};

        private void open() { try { startActivity(ringIntent(this)); } catch (Exception ignored) {} }

        private void stage2() {
            if (stage != 1) return;
            stage = 2; stageStart = System.currentTimeMillis();
            long len = s2Min(this) == 0 ? 3600_000L : s2Min(this) * 60_000L;
            if (test) len = Math.min(len, 30_000);
            stageEnd = stageStart + len;
            LocalEngine.log("⏰ שעון מעורר – שלב 2 (צלצול)");
            h.removeCallbacks(grow);
            vibrate(vib, s2Vib(this) == 6 ? 1 : s2Vib(this), s2Vib(this) == 6 ? POW_A[0] : POW_A[s2Pow(this)], true);
            if (s2Vib(this) == 6) h.postDelayed(grow, 8000);
            playSound();
            h.postDelayed(this::endStage2, len);
        }

        private void endStage2() {
            if (stage != 2) return;
            stopSound();
            if (again(this) && ++round < 3) { h.removeCallbacks(grow); stage1(); return; }
            stop(this, "נגמר הזמן בלי כיבוי");
        }

        private void playSound() {
            String s = sound(this);
            if ("none".equals(s)) return;
            try {
                AudioManager am = getSystemService(AudioManager.class);
                int v = vol(this);
                if (v > 0 && volBefore < 0) {
                    int max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM);
                    volBefore = am.getStreamVolume(AudioManager.STREAM_ALARM);
                    am.setStreamVolume(AudioManager.STREAM_ALARM, Math.max(1, Math.round(max * v / 100f)), 0);
                }
                Uri u = s.isEmpty() ? RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) : Uri.parse(s);
                if (u == null) u = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
                mp = new MediaPlayer();
                mp.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
                try { mp.setDataSource(this, u); } catch (Exception e) { mp.reset(); mp.setDataSource(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)); }
                mp.setLooping(true); mp.prepare();
                if (ramp(this)) { // עולה בהדרגה ב-30 שנ׳
                    mp.setVolume(0.1f, 0.1f);
                    for (int i = 1; i <= 10; i++) { final float x = 0.1f + 0.09f * i; h.postDelayed(() -> { try { if (mp != null) mp.setVolume(x, x); } catch (Exception ignored) {} }, i * 3000L); }
                }
                mp.start();
            } catch (Exception e) { LocalEngine.log("⏰ שעון מעורר – הצלצול נכשל: " + e.getMessage()); }
        }

        private void stopSound() {
            if (mp != null) { try { mp.stop(); mp.release(); } catch (Exception ignored) {} mp = null; }
        }

        @Override public void onDestroy() {
            stage = 0;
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
    public static class RingActivity extends Activity {
        private final Handler h = new Handler(Looper.getMainLooper());
        private final StringBuilder code = new StringBuilder();
        private TextView dots, msg, clock, title; private Button off, fp; private LinearLayout pad;
        private boolean codeOk = false, fpFallback = false, fpBusy = false;
        private int lastStage = -1;

        @Override protected void onCreate(Bundle b) {
            super.onCreate(b);
            if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true); }
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
            getWindow().setStatusBarColor(Color.BLACK); getWindow().setNavigationBarColor(Color.BLACK);
            LinearLayout root = new LinearLayout(this);
            root.setOrientation(LinearLayout.VERTICAL); root.setGravity(Gravity.CENTER_HORIZONTAL);
            root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
            root.setPadding(Ui.dp(this, 20), Ui.dp(this, 40), Ui.dp(this, 20), Ui.dp(this, 20));
            clock = Ui.text(this, "", 64, Color.WHITE, true); clock.setGravity(Gravity.CENTER); root.addView(clock);
            title = Ui.text(this, "", 18, Color.parseColor("#CBD5E1"), true); title.setGravity(Gravity.CENTER); title.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 16)); root.addView(title);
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
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(this, 78), Ui.dp(this, 78)); lp.setMargins(Ui.dp(this, 9), Ui.dp(this, 7), Ui.dp(this, 9), Ui.dp(this, 7));
                    row.addView(bt, lp);
                }
                pad.addView(row);
            }
            fp = big(root, "👆  טביעת אצבע", "#7C3AED"); fp.setOnClickListener(v -> finger());
            off = big(root, "⏹️  כבה את השעון", "#16A34A"); off.setOnClickListener(v -> { if (RingService.method(this) == ST_BTN) done("כפתור"); });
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

        private final Runnable tick = new Runnable() { @Override public void run() {
            if (RingService.stage == 0) { finish(); return; }
            if (RingService.stage != lastStage) { lastStage = RingService.stage; codeOk = false; code.setLength(0); dots.setText(""); msg.setText(""); }
            Calendar k = Calendar.getInstance();
            clock.setText(String.format("%02d:%02d", k.get(Calendar.HOUR_OF_DAY), k.get(Calendar.MINUTE)));
            int m = RingService.method(RingActivity.this);
            long now = System.currentTimeMillis();
            long left = Math.max(0, (RingService.stageEnd - now) / 1000);
            String nextTxt = RingService.stage == 1 ? "\nבעוד " + left + " שנ׳ יתחיל צלצול" : "";
            boolean wantCode = (m == ST_CODE || (m == ST_BOTH && !codeOk) || ((m == ST_FP || m == ST_BOTH) && fpFallback && !codeOk));
            boolean wantFp = (m == ST_FP || (m == ST_BOTH && codeOk)) && !fpFallback;
            String t;
            if (now < RingService.lockUntil) t = "🔒 אי אפשר לכבות עוד " + ((RingService.lockUntil - now) / 1000 + 1) + " שנ׳";
            else if (m == ST_NONE) t = RingService.stage == 1 ? "📳 בשלב הזה אי אפשר לכבות" : "🔔 אי אפשר לכבות";
            else if (m == ST_BTN) t = "🔔 אפשר לכבות בכפתור למטה";
            else if (wantFp) t = m == ST_BOTH ? "✅ הקוד נכון – עכשיו טביעת אצבע" : "👆 לכיבוי – טביעת אצבע";
            else t = "🔢 לכיבוי – הקש את הקוד הסודי" + (m == ST_BOTH ? " ואז טביעת אצבע" : "");
            title.setText(t + nextTxt);
            pad.setVisibility(wantCode ? View.VISIBLE : View.GONE);
            dots.setVisibility(wantCode ? View.VISIBLE : View.GONE);
            fp.setVisibility(wantFp ? View.VISIBLE : View.GONE);
            off.setVisibility(m == ST_BTN ? View.VISIBLE : View.GONE);
            h.postDelayed(this, 500);
        }};

        private void key(String s) {
            msg.setText("");
            int m = RingService.method(this);
            if (s.equals("⌫")) { if (code.length() > 0) code.setLength(code.length() - 1); }
            else if (s.equals("✓")) {
                if (check(this, code.toString())) {
                    if (m == ST_BOTH && !fpFallback) { codeOk = true; code.setLength(0); dots.setText(""); finger(); return; }
                    if (m == ST_CODE || m == ST_BOTH || m == ST_FP) { done("קוד"); return; }
                }
                code.setLength(0); msg.setText("❌ קוד שגוי");
            } else if (code.length() < 40) code.append(s);
            StringBuilder d = new StringBuilder(); for (int i = 0; i < code.length(); i++) d.append("●");
            dots.setText(d.toString());
        }

        private void finger() {
            if (fpBusy || Build.VERSION.SDK_INT < 28) { if (Build.VERSION.SDK_INT < 28) { fpFallback = true; msg.setText("אין טביעת אצבע בטלפון – הקש את הקוד"); } return; }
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
            RingService.stop(this, why);
            h.removeCallbacksAndMessages(null);
            finish();
        }

        @Override protected void onResume() { super.onResume(); RingService.visible = true; }
        @Override protected void onPause() { super.onPause(); RingService.visible = false; }
        @Override public void onBackPressed() { /* אין יציאה בחזור */ }
        @Override protected void onDestroy() { h.removeCallbacksAndMessages(null); super.onDestroy(); }
    }

    // ------------------------------------------------------------------ מסך ההגדרה
    public static class SetActivity extends Activity {
        private Vibrator pv;
        private final Handler h = new Handler(Looper.getMainLooper());

        @Override protected void onCreate(Bundle b) { super.onCreate(b); Ui.theme(this); getWindow().setStatusBarColor(Color.parseColor("#1E3A8A")); pv = vibrator(this); }
        @Override protected void onResume() { super.onResume(); build(); }
        @Override protected void onPause() { super.onPause(); if (pv != null) pv.cancel(); }
        @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) { build(); }

        @Override protected void onActivityResult(int req, int rc, Intent data) {
            super.onActivityResult(req, rc, data);
            if (req == 41 && rc == RESULT_OK && data != null) {
                Uri u = data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI);
                sp(this).edit().putString("alSound", u == null ? "none" : u.toString()).apply();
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
            LinearLayout hero = Ui.hero(this, "⏰ שעון מעורר", "רטט שנעצר רק כמו שתגדיר, ואחריו צלצול");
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
            TextView big = Ui.text(this, String.format("%02d:%02d", p.getInt("alH", 7), p.getInt("alM", 0)), 48, Ui.INK, true);
            big.setGravity(Gravity.CENTER); tc.addView(big);
            big.setOnClickListener(v -> pickTime());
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

            // --- איך זה יתנהג ---
            LinearLayout sc = Ui.card(this, root, "📋 מה יקרה");
            sc.addView(Ui.text(this, summary(this), 14, Ui.INK, false));

            int[] s1o = {10, 30, 60, 120, 180, 300, 600};
            LinearLayout c1c = fold(root, "s1", "1️⃣ רטט ראשון · " + dur(s1Sec(this)) + " · " + STOP[s1Stop(this)], false);
            row(c1c, "⏱️ אורך", dur(s1Sec(this)), () -> pickSec("אורך הרטט הראשון", s1o, "al1Sec", s1Sec(this), 5, 3600, false));
            row(c1c, "📳 סוג רטט", VIB[s1Vib(this)], () -> pickVib("al1Vib", s1Vib(this), s1Pow(this)));
            row(c1c, "💪 עוצמה", POW[s1Pow(this)], () -> pick("עוצמת הרטט", POW, s1Pow(this), i -> { p.edit().putInt("al1Pow", i).apply(); vibrate(pv, s1Vib(this) == 6 ? 1 : s1Vib(this), POW_A[i], false); }));
            row(c1c, "🛑 איך מכבים", STOP[s1Stop(this)], () -> pick("כיבוי בשלב הראשון", STOP, s1Stop(this), i -> p.edit().putInt("al1Stop", i).apply()));

            int[] s2o = {60, 180, 300, 600, 900, 1800};
            LinearLayout c2c = fold(root, "s2", "2️⃣ רטט + צלצול · " + (s2Min(this) == 0 ? "עד שמכבים" : dur(s2Min(this) * 60)) + " · " + STOP[s2Stop(this)], false);
            row(c2c, "⏱️ אורך", s2Min(this) == 0 ? "עד שמכבים (עד שעה)" : dur(s2Min(this) * 60), () -> pickSec("אורך השלב השני", s2o, "al2Min", s2Min(this) * 60, 60, 3600, true));
            row(c2c, "📳 סוג רטט", VIB[s2Vib(this)], () -> pickVib("al2Vib", s2Vib(this), s2Pow(this)));
            row(c2c, "💪 עוצמה", POW[s2Pow(this)], () -> pick("עוצמת הרטט", POW, s2Pow(this), i -> { p.edit().putInt("al2Pow", i).apply(); vibrate(pv, s2Vib(this) == 6 ? 1 : s2Vib(this), POW_A[i], false); }));
            row(c2c, "🎵 צליל", soundName(), this::pickSound);
            String[] vols = {"לפי הטלפון", "50%", "70%", "85%", "100%"}; int[] volv = {-1, 50, 70, 85, 100};
            int vi0 = 0; for (int i = 0; i < volv.length; i++) if (volv[i] == vol(this)) vi0 = i;
            final int vi = vi0;
            row(c2c, "🔊 ווליום", vols[vi], () -> pick("ווליום הצלצול", vols, vi, i -> p.edit().putInt("alVol", volv[i]).apply()));
            sw(c2c, "📈 הצלצול עולה בהדרגה (30 שנ׳)", "alRamp", ramp(this));
            row(c2c, "🛑 איך מכבים", STOP[s2Stop(this)], () -> pick("כיבוי בשלב השני", STOP, s2Stop(this), i -> p.edit().putInt("al2Stop", i).apply()));
            sw(c2c, "🔁 לא כיבית עד הסוף – מתחיל שוב משלב 1 (עד 3 סבבים)", "alAgain", again(this));

            int[] lo = {0, 15, 30, 60, 120, 300};
            LinearLayout lc = fold(root, "lock", "🔒 ממתי אפשר לכבות · " + (lockSec(this) == 0 ? "מההתחלה" : "אחרי " + dur(lockSec(this))), false);
            Ui.note(this, lc, "זמן מההתחלה שבו שום דרך לא מכבה – גם לא קוד או טביעת אצבע.");
            row(lc, "⏱️ נעילה", lockSec(this) == 0 ? "מההתחלה" : dur(lockSec(this)) + " ראשונות", () -> pickSec("ממתי אפשר לכבות", lo, "alLock", lockSec(this), 0, 3600, false));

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
            Ui.step(this, pc, 2, nt, "התראות", "בלי זה המסך לא נפתח", "אפשר", v -> requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 4));
            Ui.step(this, pc, 3, fs, "מסך מלא מעל הנעילה", "המסך של השעון נפתח על מסך כבוי", "פתח", v -> open("android.settings.MANAGE_APP_USE_FULL_SCREEN_INTENT"));
            Ui.step(this, pc, 4, ov, "הצגה מעל אפליקציות", "כדי שיציאה מהמסך תחזיר אותו מיד", "פתח", v -> open(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
            Ui.step(this, pc, 5, batt, "בלי חיסכון סוללה", "אחרת הטלפון עלול לעצור את השעון בלילה", "פתח", v -> open(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS));
            if (Build.MANUFACTURER.toLowerCase().matches(".*(xiaomi|redmi|poco).*"))
                Ui.note(this, pc, "בשיאומי: בהגדרות האפליקציה ← \"הרשאות נוספות\" ← להדליק \"הצגת חלונות קופצים בזמן ריצה ברקע\" ו\"הצגה במסך הנעילה\".");

            LinearLayout xc = fold(root, "test", "🧪 בדיקה", false);
            Ui.note(this, xc, "בעוד 5 שניות, עם כל ההגדרות שלך אבל בקיצור: שלב 1 עד 10 שנ׳, שלב 2 עד 30 שנ׳, נעילה עד 5 שנ׳.");
            Ui.button(this, xc, "🧪 נסה עכשיו", false, v -> { testSoon(this); Ui.note(this, xc, "⏳ מתחיל בעוד 5 שניות – אפשר לכבות את המסך"); });
            Ui.note(this, xc, "חשוב לדעת: כיבוי של הטלפון כולו או \"עצירה בכוח\" של האפליקציה בהגדרות כן יעצרו את השעון – את זה אנדרואיד לא מאפשר לחסום.");
            show(sv);
        }

        /** שורת הגדרה: שם + הערך הנוכחי, לחיצה = בחירה */
        private void row(LinearLayout parent, String name, String value, Runnable click) {
            LinearLayout r = new LinearLayout(this); r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(0, Ui.dp(this, 11), 0, Ui.dp(this, 11));
            r.addView(Ui.text(this, name, 15, Ui.INK, true), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            TextView v = Ui.text(this, value + "  ‹", 15, Ui.PRI, true); r.addView(v);
            r.setOnClickListener(x -> click.run());
            parent.addView(r); parent.addView(Ui.divider(this));
        }

        private void sw(LinearLayout parent, String text, String key, boolean on) {
            Switch s = new Switch(this); s.setText(text); s.setTextSize(15); s.setTextColor(Ui.INK); s.setChecked(on);
            s.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 10));
            s.setOnCheckedChangeListener((x, b) -> { sp(this).edit().putBoolean(key, b).apply(); build(); });
            parent.addView(s); parent.addView(Ui.divider(this));
        }

        interface Pick { void on(int i); }
        private void pick(String title, String[] items, int cur, Pick done) {
            Ui.dialog(this).setTitle(title).setSingleChoiceItems(items, cur, (d, i) -> { done.on(i); d.dismiss(); build(); })
                    .setNegativeButton("סגור", null).show();
        }

        /** סוג רטט – כל בחירה מרטטת 3 שנ׳ לדוגמה; נשאר פתוח עד "סגור" */
        private void pickVib(String key, int cur, int pow) {
            Ui.dialog(this).setTitle("📳 סוג רטט (נוגעים – מרגישים)").setSingleChoiceItems(VIB, cur, (d, i) -> {
                sp(this).edit().putInt(key, i).apply();
                vibrate(pv, i == 6 ? 1 : i, i == 6 ? POW_A[0] : POW_A[pow], true);
                h.removeCallbacksAndMessages(null); h.postDelayed(() -> pv.cancel(), 3000);
            }).setPositiveButton("סגור", null).setOnDismissListener(d -> { pv.cancel(); build(); }).show();
        }

        /** משך: רשימה + "מספר אחר"; minutes=true → נשמר בדקות ויש גם "עד שמכבים" */
        private void pickSec(String title, int[] opts, String key, int cur, int min, int max, boolean minutes) {
            int n = opts.length + (minutes ? 2 : 1);
            String[] L = new String[n]; int sel = -1;
            for (int i = 0; i < opts.length; i++) { L[i] = opts[i] == 0 ? "מההתחלה" : dur(opts[i]); if (opts[i] == cur) sel = i; }
            if (minutes) { L[opts.length] = "עד שמכבים (עד שעה)"; if (cur == 0) sel = opts.length; }
            L[n - 1] = "✏️ מספר אחר…";
            final int fs = sel;
            Ui.dialog(this).setTitle(title).setSingleChoiceItems(L, fs, (d, i) -> {
                d.dismiss();
                if (i < opts.length) save(key, opts[i], minutes);
                else if (minutes && i == opts.length) sp(this).edit().putInt(key, 0).apply();
                else { custom(title, key, min, max, minutes); return; }
                build();
            }).setNegativeButton("סגור", null).show();
        }

        private void save(String key, int sec, boolean minutes) { sp(this).edit().putInt(key, minutes ? Math.max(1, sec / 60) : sec).apply(); }

        private void custom(String title, String key, int min, int max, boolean minutes) {
            EditText e = new EditText(this); e.setInputType(InputType.TYPE_CLASS_NUMBER); e.setHint(minutes ? "דקות" : "שניות");
            e.setPadding(Ui.dp(this, 20), Ui.dp(this, 14), Ui.dp(this, 20), Ui.dp(this, 14));
            Ui.dialog(this).setTitle(title + (minutes ? " (בדקות)" : " (בשניות)")).setView(e).setPositiveButton("💾 שמור", (d, w) -> {
                try {
                    int v = Integer.parseInt(e.getText().toString().trim());
                    int sec = minutes ? v * 60 : v;
                    sec = Math.max(min, Math.min(max, sec));
                    save(key, sec, minutes);
                } catch (Exception ignored) {}
                build();
            }).setNegativeButton("ביטול", null).show();
        }

        private String soundName() {
            String s = sound(this);
            if ("none".equals(s)) return "בלי צליל (רק רטט)";
            try {
                Uri u = s.isEmpty() ? RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) : Uri.parse(s);
                String n = RingtoneManager.getRingtone(this, u).getTitle(this);
                return (s.isEmpty() ? "ברירת מחדל: " : "") + n;
            } catch (Exception e) { return "צליל השעון של הטלפון"; }
        }

        private void pickSound() {
            String s = sound(this);
            Intent i = new Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                    .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM | RingtoneManager.TYPE_RINGTONE)
                    .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "🎵 צליל לשעון המעורר")
                    .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
                    .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, false)
                    .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, "none".equals(s) ? null : s.isEmpty() ? RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) : Uri.parse(s));
            try { startActivityForResult(i, 41); } catch (Exception ignored) {}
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
