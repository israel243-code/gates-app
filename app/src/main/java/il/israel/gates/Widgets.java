package il.israel.gates;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.SystemClock;
import android.view.View;
import android.webkit.CookieManager;
import android.widget.RemoteViews;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Calendar;

/** 📲 28/12 (הבעלים: "ווידגטים מעניינים, לרכב למשימות לשעון המעורר, וכפתורים מהירים"):
 *  הרכב והמשימות – מהשרת (task?a=widget, אותה כניסה של הדשבורד), עם שעת הנתון; השעון – מקומי.
 *  אין בווידג'ט פעולות על הרכב (פתיחה / נעילה רק באפליקציה), ואת השעון אפשר רק להדליק – לא לכבות בטעות. */
final class Widgets {
    private Widgets() {}
    private static final String REF = "il.israel.gates.WG_REFRESH", ON = "il.israel.gates.WG_ALARM_ON";

    private static SharedPreferences sp(Context c) { return c.getSharedPreferences("gates", Context.MODE_PRIVATE); }
    private static int[] ids(Context c, Class<?> k) { return AppWidgetManager.getInstance(c).getAppWidgetIds(new ComponentName(c, k)); }
    private static boolean any(Context c) { return ids(c, Car.class).length > 0 || ids(c, Tasks.class).length > 0; }

    /** שליפה מהשרת וציור מחדש. רק מחוץ ל-UI thread */
    static void fetch(Context c) {
        if (!any(c) || !Prefs.isDash(Prefs.admin(c))) return;
        String err = null;
        try {
            String base = Prefs.admin(c).split("#")[0].replaceAll("/+$", "");
            HttpURLConnection h = (HttpURLConnection) new URL(base + "/task?a=widget").openConnection();
            h.setConnectTimeout(8000); h.setReadTimeout(8000);
            String ck = CookieManager.getInstance().getCookie(base + "/");
            if (ck != null) h.setRequestProperty("Cookie", ck);
            h.setRequestProperty("User-Agent", "GatesApp Widget");
            int code = h.getResponseCode();
            if (code != 200) err = code == 401 || code == 403 ? "צריך להתחבר באפליקציה" : "השרת לא ענה";
            else {
                StringBuilder sb = new StringBuilder();
                try (InputStream in = h.getInputStream()) { byte[] b = new byte[4096]; java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream(); int n; while ((n = in.read(b)) > 0) o.write(b, 0, n); sb.append(o.toString("UTF-8")); }
                JSONObject j = new JSONObject(sb.toString());
                if (j.optInt("ok") != 1) err = "צריך להתחבר באפליקציה";
                else sp(c).edit().putString("wgData", j.toString()).putLong("wgAt", System.currentTimeMillis()).apply();
            }
        } catch (org.json.JSONException e) { err = "צריך להתחבר באפליקציה"; }
        catch (Exception e) { err = "אין תקשורת"; }
        sp(c).edit().putString("wgErr", err == null ? "" : err).apply();
        draw(c);
    }
    static void refresh(Context c0) {
        final Context c = c0.getApplicationContext();
        try { if (any(c)) new Thread(() -> fetch(c)).start(); } catch (Exception e) { /* בלי */ }
    }
    private static void draw(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        for (int id : ids(c, Car.class)) m.updateAppWidget(id, carViews(c));
        for (int id : ids(c, Tasks.class)) m.updateAppWidget(id, taskViews(c));
    }

    private static JSONObject data(Context c) { try { return new JSONObject(sp(c).getString("wgData", "")); } catch (Exception e) { return null; } }
    private static String hm(long t) {
        Calendar k = Calendar.getInstance(); k.setTimeInMillis(t);
        String s = String.format("%02d:%02d", k.get(Calendar.HOUR_OF_DAY), k.get(Calendar.MINUTE));
        Calendar n = Calendar.getInstance();
        return k.get(Calendar.DAY_OF_YEAR) == n.get(Calendar.DAY_OF_YEAR) ? s : k.get(Calendar.DAY_OF_MONTH) + "/" + (k.get(Calendar.MONTH) + 1) + " " + s;
    }

    private static PendingIntent open(Context c, int req, String hash, boolean mtg) {
        Intent i = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (hash != null) i.putExtra("openHash", hash);
        if (mtg) i.putExtra("mtgStart", true);
        return PendingIntent.getActivity(c, req, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
    private static PendingIntent act(Context c, int req, String a) {
        return PendingIntent.getBroadcast(c, req, new Intent(c, Act.class).setAction(a), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    // ---------------- 🚗 ----------------
    private static RemoteViews carViews(Context c) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.wg_car);
        v.setOnClickPendingIntent(R.id.wgRoot, open(c, 4501, "go-car", false));
        v.setOnClickPendingIntent(R.id.wcOpen, open(c, 4501, "go-car", false));
        v.setOnClickPendingIntent(R.id.wcCharge, open(c, 4502, "go-charge", false));
        v.setOnClickPendingIntent(R.id.wcGates, open(c, 4503, "go-gates", false));
        v.setOnClickPendingIntent(R.id.wcRef, act(c, 4504, REF));
        JSONObject d = data(c), car = d == null ? null : d.optJSONObject("car");
        String err = sp(c).getString("wgErr", "");
        if (car == null) { v.setTextViewText(R.id.wcState, err.isEmpty() ? "אין עדיין נתונים מהרכב" : "⚠️ " + err); return v; }
        long at = car.optLong("at");
        boolean old = System.currentTimeMillis() - at > 10 * 60_000L; // נתון ישן: לא מציגים טעינה / מזגן כאילו הם עכשיו
        v.setTextViewText(R.id.wcAt, (err.isEmpty() ? "" : "⚠️ ") + "נכון ל-" + hm(at));
        int soc = car.isNull("soc") ? -1 : (int) Math.round(car.optDouble("soc"));
        v.setTextViewText(R.id.wcSoc, soc < 0 ? "–%" : soc + "%");
        v.setTextColor(R.id.wcSoc, soc >= 0 && soc < 20 ? Color.parseColor("#F87171") : Color.WHITE);
        v.setTextViewText(R.id.wcKm, car.isNull("km") ? "" : Math.round(car.optDouble("km")) + " ק״מ טווח");
        v.setProgressBar(R.id.wcBar, 100, Math.max(0, soc), false);
        StringBuilder s = new StringBuilder();
        if (!car.isNull("locked")) s.append(car.optInt("locked") == 1 ? "🔒 נעול" : "🔓 לא נעול");
        if (!old && car.optInt("dis") == 1) s.append(" · 🔋 מספק חשמל").append(car.optDouble("kw") > 0 ? " · " + car.optDouble("kw") + " קו״ט" : "");
        else if (!old && car.optInt("charging") == 1) s.append(" · ⚡ בטעינה");
        if (!old && car.optInt("ac") == 1) s.append(" · ❄️ מזגן דולק");
        if (!car.isNull("parked") && car.optInt("parked") == 0 && !old) s.append(" · בנסיעה");
        if (old) s.append(" · הרכב לא מדווח כרגע");
        v.setTextViewText(R.id.wcState, s.toString());
        return v;
    }

    // ---------------- ✅ ----------------
    private static RemoteViews taskViews(Context c) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.wg_tasks);
        v.setOnClickPendingIntent(R.id.wgRoot, open(c, 4510, "tasks", false));
        v.setOnClickPendingIntent(R.id.wtChat, open(c, 4511, "go-chat", false));
        v.setOnClickPendingIntent(R.id.wtRef, act(c, 4504, REF));
        int[] rows = {R.id.wtT0, R.id.wtT1, R.id.wtT2, R.id.wtT3, R.id.wtT4};
        for (int r : rows) v.setViewVisibility(r, View.GONE);
        JSONObject d = data(c), t = d == null ? null : d.optJSONObject("tasks");
        String err = sp(c).getString("wgErr", "");
        if (t == null) { v.setViewVisibility(R.id.wtEmpty, View.VISIBLE); v.setTextViewText(R.id.wtEmpty, err.isEmpty() ? "אין עדיין נתונים" : "⚠️ " + err); return v; }
        int urgent = t.optInt("late") + t.optInt("today");
        v.setTextViewText(R.id.wtHead, "✅ משימות · " + t.optInt("n") + (urgent > 0 ? "  🔴 " + urgent : ""));
        v.setTextViewText(R.id.wtAt, (err.isEmpty() ? "" : "⚠️ ") + hm(sp(c).getLong("wgAt", 0)));
        JSONArray L = t.optJSONArray("list");
        int n = L == null ? 0 : Math.min(rows.length, L.length());
        v.setViewVisibility(R.id.wtEmpty, n == 0 ? View.VISIBLE : View.GONE);
        v.setTextViewText(R.id.wtEmpty, "🎉 אין משימות פתוחות");
        for (int i = 0; i < n; i++) {
            JSONObject x = L.optJSONObject(i);
            String g = x.optString("group"), dot = "late".equals(g) ? "🔴" : "today".equals(g) ? "🟠" : "soon".equals(g) ? "🟡" : "⚪";
            v.setViewVisibility(rows[i], View.VISIBLE);
            v.setTextViewText(rows[i], dot + " " + x.optString("title"));
            v.setOnClickPendingIntent(rows[i], open(c, 4520 + i, "tasks/" + x.optInt("id"), false));
        }
        return v;
    }

    // ---------------- ⏰ ----------------
    static void clock(Context c) {
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            for (int id : ids(c, Clock.class)) m.updateAppWidget(id, clockViews(c));
        } catch (Exception e) { /* בלי */ }
    }
    private static RemoteViews clockViews(Context c) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.wg_alarm);
        PendingIntent set = Alarm.showPi(c);
        v.setOnClickPendingIntent(R.id.wgRoot, set);
        SharedPreferences p = sp(c);
        long t = Alarm.next(c);
        v.setTextViewText(R.id.waTime, String.format("%02d:%02d", p.getInt("alH", 7), p.getInt("alM", 0)));
        if (t == 0) {
            v.setTextColor(R.id.waTime, Color.parseColor("#6B7280"));
            v.setTextViewText(R.id.waDay, "כבוי");
            v.setViewVisibility(R.id.waLeft, View.GONE);
            v.setTextViewText(R.id.waBtn, "להדליק");
            v.setOnClickPendingIntent(R.id.waBtn, act(c, 4530, ON));
        } else {
            v.setTextColor(R.id.waTime, Color.WHITE);
            String w = Alarm.when(t); int at = w.indexOf(" ב-");
            v.setTextViewText(R.id.waDay, at > 0 ? w.substring(0, at) : "");
            v.setViewVisibility(R.id.waLeft, View.VISIBLE);
            v.setChronometerCountDown(R.id.waLeft, true);
            v.setChronometer(R.id.waLeft, SystemClock.elapsedRealtime() + (t - System.currentTimeMillis()), "בעוד %s", true);
            v.setTextViewText(R.id.waBtn, "הגדרות");
            v.setOnClickPendingIntent(R.id.waBtn, set);
        }
        return v;
    }

    // ---------------- ⚡ ----------------
    private static RemoteViews quickViews(Context c) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.wg_quick);
        v.setOnClickPendingIntent(R.id.wq0, open(c, 4540, "go-chat", false));
        v.setOnClickPendingIntent(R.id.wq1, open(c, 4541, "tasks", false));
        v.setOnClickPendingIntent(R.id.wq2, open(c, 4501, "go-car", false));
        v.setOnClickPendingIntent(R.id.wq3, open(c, 4503, "go-gates", false));
        v.setOnClickPendingIntent(R.id.wq4, open(c, 4544, "go-mtg", true));
        v.setOnClickPendingIntent(R.id.wq5, PendingIntent.getActivity(c, 4545, new Intent(c, RadioActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        v.setOnClickPendingIntent(R.id.wq6, open(c, 4546, "go-house", false));
        v.setOnClickPendingIntent(R.id.wq7, open(c, 4502, "go-charge", false));
        return v;
    }

    /** חלון "להוסיף למסך הבית?" של המערכת */
    static void pin(Context c, Class<?> k) {
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            if (m.isRequestPinAppWidgetSupported() && m.requestPinAppWidget(new ComponentName(c, k), null, null)) return;
        } catch (Exception e) { /* נפתח ידנית */ }
        Toast.makeText(c, "להוסיף ידנית: לחיצה ארוכה על מסך הבית ← ווידג'טים", Toast.LENGTH_LONG).show();
    }

    public static final class Car extends AppWidgetProvider {
        @Override public void onUpdate(Context c, AppWidgetManager m, int[] ids) { for (int id : ids) m.updateAppWidget(id, carViews(c)); later(this.goAsync(), c); }
    }
    public static final class Tasks extends AppWidgetProvider {
        @Override public void onUpdate(Context c, AppWidgetManager m, int[] ids) { for (int id : ids) m.updateAppWidget(id, taskViews(c)); later(this.goAsync(), c); }
    }
    public static final class Clock extends AppWidgetProvider {
        @Override public void onUpdate(Context c, AppWidgetManager m, int[] ids) { for (int id : ids) m.updateAppWidget(id, clockViews(c)); }
    }
    public static final class Quick extends AppWidgetProvider {
        @Override public void onUpdate(Context c, AppWidgetManager m, int[] ids) { for (int id : ids) m.updateAppWidget(id, quickViews(c)); }
    }
    private static void later(BroadcastReceiver.PendingResult r, Context c0) {
        final Context c = c0.getApplicationContext();
        new Thread(() -> { try { fetch(c); } finally { if (r != null) r.finish(); } }).start();
    }

    /** ⟳ והדלקת השעון מהווידג'ט */
    public static final class Act extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent i) {
            if (REF.equals(i.getAction())) { later(goAsync(), c); return; }
            if (ON.equals(i.getAction())) {
                sp(c).edit().putBoolean("alOn", true).apply();
                String err = Alarm.schedule(c);
                Toast.makeText(c, err != null ? "⚠️ " + err : "✅ יצלצל " + Alarm.when(Alarm.next(c)), Toast.LENGTH_LONG).show();
            }
        }
    }
}
