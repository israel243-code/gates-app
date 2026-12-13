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
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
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
import java.util.Calendar;

/**
 * ⏰ שעון מעורר ברטט (13/12, הבעלים): שלב 1 – דקה של רטט בלבד, נעצר רק בקוד סודי ארוך (10+ ספרות).
 * שלב 2 (אחרי הדקה) – רטט חזק + צלצול, ואז אפשר לכבות גם בלחיצה על כפתור. אחרי 10 דק' בשלב 2 נעצר לבד.
 * הקוד נשמר רק כגיבוב (SHA-256 + מלח) בטלפון. המסך נפתח מעל מסך הנעילה; "חזור" לא עובד, ויציאה מהמסך = נפתח שוב.
 */
final class Alarm {
    private Alarm() {}
    static final long STAGE1 = 60_000, STAGE2_MAX = 10 * 60_000, TEST1 = 10_000;
    static final int MIN_CODE = 10;
    static final String[] DAYS = {"א", "ב", "ג", "ד", "ה", "ו", "ש"};

    static SharedPreferences sp(Context c) { return c.getSharedPreferences("gates", Context.MODE_PRIVATE); }
    static boolean hasCode(Context c) { return sp(c).getString("alHash", null) != null; }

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

    /** הזמן הבא לצלצול (ימים: ביט 0 = ראשון); 0 = כבוי */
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
        if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) return "אין הרשאה לשעון מדויק";
        try {
            PendingIntent show = PendingIntent.getActivity(c, 7703, new Intent(c, SetActivity.class), PendingIntent.FLAG_IMMUTABLE);
            am.setAlarmClock(new AlarmManager.AlarmClockInfo(t, show), firePi(c, false));
            return null;
        } catch (Exception e) { return "השעון לא נקבע: " + e.getMessage(); }
    }

    static void testSoon(Context c) {
        AlarmManager am = c.getSystemService(AlarmManager.class);
        long t = System.currentTimeMillis() + 5000;
        try { am.setAlarmClock(new AlarmManager.AlarmClockInfo(t, null), firePi(c, true)); }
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
        static volatile int stage = 0; // 0 = לא מצלצל, 1 = רטט בלבד (קוד), 2 = רטט + צלצול (כפתור)
        static volatile boolean visible = false;
        static volatile long stage2At = 0;
        private final Handler h = new Handler(Looper.getMainLooper());
        private Vibrator vib; private MediaPlayer mp; private PowerManager.WakeLock wl; private int volBefore = -1;

        static void stop(Context c, String why) {
            LocalEngine.log("⏰ שעון מעורר – נעצר (" + why + ")");
            stage = 0;
            c.stopService(new Intent(c, RingService.class));
        }

        @Override public IBinder onBind(Intent i) { return null; }

        @Override public int onStartCommand(Intent i, int f, int id) {
            if (stage != 0) return START_NOT_STICKY;
            boolean test = i != null && i.getBooleanExtra("test", false);
            NotificationManager nm = getSystemService(NotificationManager.class);
            NotificationChannel ch = new NotificationChannel("alarm", "⏰ שעון מעורר", NotificationManager.IMPORTANCE_HIGH);
            ch.setSound(null, null); ch.enableVibration(false); ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC); ch.setBypassDnd(true);
            nm.createNotificationChannel(ch);
            PendingIntent full = PendingIntent.getActivity(this, 7704, ringIntent(this), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(this, "alarm").setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle("⏰ בוקר טוב").setContentText("להפסקה – הקש את הקוד הסודי")
                    .setCategory(Notification.CATEGORY_ALARM).setOngoing(true).setFullScreenIntent(full, true).setContentIntent(full).build();
            if (Build.VERSION.SDK_INT >= 34) startForeground(7705, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(7705, n);
            wl = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "gates:alarm");
            wl.acquire(STAGE2_MAX + STAGE1 + 60_000);
            vib = Build.VERSION.SDK_INT >= 31 ? getSystemService(VibratorManager.class).getDefaultVibrator() : getSystemService(Vibrator.class);
            stage = 1; stage2At = System.currentTimeMillis() + (test ? TEST1 : STAGE1);
            vibrate(new long[]{0, 900, 350}, new int[]{0, 255, 0});
            open();
            h.postDelayed(this::stage2, test ? TEST1 : STAGE1);
            h.postDelayed(watch, 2500);
            return START_NOT_STICKY;
        }

        /** מסך השעון יצא מהתצוגה (בית / אפליקציה אחרת) – פותחים שוב */
        private final Runnable watch = new Runnable() { @Override public void run() {
            if (stage == 0) return;
            if (!visible) open();
            h.postDelayed(this, 2500);
        }};

        private void open() { try { startActivity(ringIntent(this)); } catch (Exception ignored) {} }

        private void vibrate(long[] t, int[] a) {
            if (vib == null) return;
            vib.cancel();
            AudioAttributes aa = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build();
            vib.vibrate(vib.hasAmplitudeControl() ? VibrationEffect.createWaveform(t, a, 0) : VibrationEffect.createWaveform(t, 0), aa);
        }

        private void stage2() {
            if (stage != 1) return;
            stage = 2;
            LocalEngine.log("⏰ שעון מעורר – שלב 2 (צלצול)");
            vibrate(new long[]{0, 1400, 200}, new int[]{0, 255, 0});
            try {
                AudioManager am = getSystemService(AudioManager.class);
                int max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM), cur = am.getStreamVolume(AudioManager.STREAM_ALARM);
                if (cur < max * 0.8) { volBefore = cur; am.setStreamVolume(AudioManager.STREAM_ALARM, (int) Math.ceil(max * 0.8), 0); }
                Uri u = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
                if (u == null) u = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
                mp = new MediaPlayer();
                mp.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
                mp.setDataSource(this, u); mp.setLooping(true); mp.prepare(); mp.start();
            } catch (Exception e) { LocalEngine.log("⏰ שעון מעורר – הצלצול נכשל: " + e.getMessage()); }
            h.postDelayed(() -> stop(this, "10 דק׳ בלי כיבוי"), STAGE2_MAX);
        }

        @Override public void onDestroy() {
            stage = 0;
            h.removeCallbacksAndMessages(null);
            if (vib != null) vib.cancel();
            if (mp != null) { try { mp.stop(); mp.release(); } catch (Exception ignored) {} mp = null; }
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
        private TextView dots, msg, clock, title; private Button off;

        @Override protected void onCreate(Bundle b) {
            super.onCreate(b);
            if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true); }
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
            getWindow().setStatusBarColor(Color.BLACK); getWindow().setNavigationBarColor(Color.BLACK);
            LinearLayout root = new LinearLayout(this);
            root.setOrientation(LinearLayout.VERTICAL); root.setGravity(Gravity.CENTER_HORIZONTAL);
            root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
            root.setBackgroundColor(Color.parseColor("#0B1220"));
            root.setPadding(Ui.dp(this, 20), Ui.dp(this, 40), Ui.dp(this, 20), Ui.dp(this, 20));
            clock = Ui.text(this, "", 64, Color.WHITE, true); clock.setGravity(Gravity.CENTER); root.addView(clock);
            title = Ui.text(this, "", 18, Color.parseColor("#CBD5E1"), true); title.setGravity(Gravity.CENTER); title.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 16)); root.addView(title);
            dots = Ui.text(this, "", 30, Color.WHITE, true); dots.setGravity(Gravity.CENTER); dots.setMinHeight(Ui.dp(this, 44)); root.addView(dots);
            msg = Ui.text(this, "", 15, Color.parseColor("#F87171"), true); msg.setGravity(Gravity.CENTER); msg.setMinHeight(Ui.dp(this, 26)); root.addView(msg);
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
                root.addView(row);
            }
            off = new Button(this); off.setText("⏹️  כבה את השעון"); off.setTextSize(22); off.setTextColor(Color.WHITE); off.setAllCaps(false);
            off.setBackground(Ui.round(Color.parseColor("#16A34A"), Ui.dp(this, 20))); off.setStateListAnimator(null);
            off.setPadding(0, Ui.dp(this, 16), 0, Ui.dp(this, 16));
            off.setOnClickListener(v -> { if (RingService.stage == 2) done("כפתור בשלב 2"); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT); lp.setMargins(0, Ui.dp(this, 18), 0, 0);
            root.addView(off, lp);
            ScrollView sv = new ScrollView(this); sv.setBackgroundColor(Color.parseColor("#0B1220")); sv.addView(root); setContentView(sv);
            tick.run();
        }

        private final Runnable tick = new Runnable() { @Override public void run() {
            if (RingService.stage == 0) { finish(); return; }
            Calendar k = Calendar.getInstance();
            clock.setText(String.format("%02d:%02d", k.get(Calendar.HOUR_OF_DAY), k.get(Calendar.MINUTE)));
            boolean s2 = RingService.stage == 2;
            long left = Math.max(0, (RingService.stage2At - System.currentTimeMillis()) / 1000);
            title.setText(s2 ? "🔔 אפשר לכבות בכפתור למטה (או בקוד)" : "📳 להפסקת הרטט – הקש את הקוד הסודי\nבעוד " + left + " שנ׳ יתחיל צלצול");
            off.setVisibility(s2 ? View.VISIBLE : View.GONE);
            h.postDelayed(this, 500);
        }};

        private void key(String s) {
            msg.setText("");
            if (s.equals("⌫")) { if (code.length() > 0) code.setLength(code.length() - 1); }
            else if (s.equals("✓")) {
                if (check(this, code.toString())) { done("קוד"); return; }
                code.setLength(0); msg.setText("❌ קוד שגוי");
            } else if (code.length() < 40) code.append(s);
            StringBuilder d = new StringBuilder(); for (int i = 0; i < code.length(); i++) d.append("●");
            dots.setText(d.toString());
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
        @Override protected void onCreate(Bundle b) { super.onCreate(b); Ui.theme(this); getWindow().setStatusBarColor(Color.parseColor("#1E3A8A")); }
        @Override protected void onResume() { super.onResume(); build(); }
        @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) { build(); }

        private void build() {
            SharedPreferences p = sp(this);
            ScrollView sv = new ScrollView(this); sv.setBackgroundColor(Ui.BG);
            LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
            root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL); root.setPadding(0, 0, 0, Ui.dp(this, 28)); sv.addView(root);
            LinearLayout hero = Ui.hero(this, "⏰ שעון מעורר", "דקה של רטט שנעצר רק בקוד הסודי, ואחריה צלצול");
            TextView back = Ui.text(this, "→ חזרה", 16, Color.WHITE, true); back.setPadding(0, 0, 0, Ui.dp(this, 12));
            back.setOnClickListener(v -> finish()); hero.addView(back, 0); root.addView(hero);

            // --- הקוד ---
            boolean hc = hasCode(this);
            LinearLayout kc = Ui.card(this, root, hc ? "🔑 הקוד הסודי · מוגדר" : "🔑 קודם – קוד סודי");
            Ui.note(this, kc, "לפחות " + MIN_CODE + " ספרות. זה הדרך היחידה לעצור את הרטט בדקה הראשונה. הקוד לא נשמר בשום מקום מלבד הטלפון (מוצפן), ואין דרך לשחזר אותו – כדאי לרשום אותו בצד.");
            final EditText old = hc ? field(kc, "הקוד הנוכחי") : null;
            final EditText c1 = field(kc, hc ? "קוד חדש" : "קוד סודי"), c2 = field(kc, "שוב, לאימות");
            final TextView km = Ui.note(this, kc, "");
            Ui.button(this, kc, hc ? "💾 החלף קוד" : "💾 שמור קוד", true, v -> {
                String a = c1.getText().toString(), z = c2.getText().toString();
                if (old != null && !check(this, old.getText().toString())) { km.setText("❌ הקוד הנוכחי שגוי"); return; }
                if (a.length() < MIN_CODE) { km.setText("❌ צריך לפחות " + MIN_CODE + " ספרות"); return; }
                if (!a.equals(z)) { km.setText("❌ שני הקודים לא זהים"); return; }
                setCode(this, a); km.setText("✅ הקוד נשמר"); build();
            });
            if (!hc) { setContentView(sv); return; }

            // --- השעה ---
            LinearLayout tc = Ui.card(this, root, "🕖 השעה");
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

            // --- הרשאות ---
            NotificationManager nm = getSystemService(NotificationManager.class);
            AlarmManager am = getSystemService(AlarmManager.class);
            boolean exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms();
            boolean nt = Build.VERSION.SDK_INT < 33 || checkSelfPermission("android.permission.POST_NOTIFICATIONS") == 0;
            boolean fs = Build.VERSION.SDK_INT < 34 || nm.canUseFullScreenIntent();
            boolean ov = Settings.canDrawOverlays(this);
            boolean batt = getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());
            int ok = (exact ? 1 : 0) + (nt ? 1 : 0) + (fs ? 1 : 0) + (ov ? 1 : 0) + (batt ? 1 : 0);
            LinearLayout pc = Ui.card(this, root, "🔐 כדי שיעבוד בבוקר · " + ok + " מתוך 5");
            Ui.step(this, pc, 1, exact, "שעון מדויק", "כדי שיתחיל בדיוק בזמן", "פתח", v -> open(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM));
            Ui.step(this, pc, 2, nt, "התראות", "בלי זה המסך לא נפתח", "אפשר", v -> requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 4));
            Ui.step(this, pc, 3, fs, "מסך מלא מעל הנעילה", "המסך של השעון נפתח על מסך כבוי", "פתח", v -> open("android.settings.MANAGE_APP_USE_FULL_SCREEN_INTENT"));
            Ui.step(this, pc, 4, ov, "הצגה מעל אפליקציות", "כדי שיציאה מהמסך תחזיר אותו מיד", "פתח", v -> open(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
            Ui.step(this, pc, 5, batt, "בלי חיסכון סוללה", "אחרת הטלפון עלול לעצור את השעון בלילה", "פתח", v -> open(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS));
            if (Build.MANUFACTURER.toLowerCase().matches(".*(xiaomi|redmi|poco).*"))
                Ui.note(this, pc, "בשיאומי: בהגדרות האפליקציה ← \"הרשאות נוספות\" ← להדליק \"הצגת חלונות קופצים בזמן ריצה ברקע\" ו\"הצגה במסך הנעילה\".");

            LinearLayout xc = Ui.card(this, root, "🧪 בדיקה");
            Ui.note(this, xc, "בעוד 5 שניות: 10 שניות רטט (נעצר רק בקוד), ואז צלצול עם כפתור כיבוי.");
            Ui.button(this, xc, "🧪 נסה עכשיו", false, v -> { testSoon(this); Ui.note(this, xc, "⏳ מתחיל בעוד 5 שניות – אפשר לכבות את המסך"); });
            Ui.note(this, xc, "חשוב לדעת: כיבוי של הטלפון כולו או \"עצירה בכוח\" של האפליקציה בהגדרות כן יעצרו את הרטט – את זה אנדרואיד לא מאפשר לחסום.");
            setContentView(sv);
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
