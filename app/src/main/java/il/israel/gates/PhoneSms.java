package il.israel.gates;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.provider.Telephony;
import android.telephony.SmsMessage;
import android.webkit.CookieManager;

import org.json.JSONArray;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Pattern;

/** 📱 30/12 (הבעלים): הודעות SMS מהטלפון אל העוזר – רק במצב מנהל (Brand). קודי אימות לא יוצאים מהטלפון. */
final class PhoneSms {
    private PhoneSms() {}
    private static final Pattern SECRET = Pattern.compile("(קוד|סיסמ|אימות|חד[ -]?פעמי|\\bcode\\b|\\botp\\b|\\bpin\\b|passcode|password|verif)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern DIGITS = Pattern.compile("(?<![\\d.,])(\\d{4,8}|\\d{3}[- ]\\d{3})(?![\\d.,]*\\d)");
    private static final Pattern ONLY = Pattern.compile("^\\D{0,12}\\d{4,8}\\D{0,12}$");
    private static final Pattern WEB_OTP = Pattern.compile("^@\\S+ #\\S+", Pattern.MULTILINE);
    private static final Object LOCK = new Object();

    static boolean isCode(String t) {
        return (SECRET.matcher(t).find() && DIGITS.matcher(t).find()) || ONLY.matcher(t.trim()).find() || WEB_OTP.matcher(t).find();
    }

    private static SharedPreferences sp(Context c) { return c.getSharedPreferences("phonesms", Context.MODE_PRIVATE); }
    private static JSONArray queue(Context c) { try { return new JSONArray(sp(c).getString("q", "[]")); } catch (Exception e) { return new JSONArray(); } }

    private static void add(Context c, String body) {
        synchronized (LOCK) {
            JSONArray q = queue(c);
            q.put(body);
            while (q.length() > 100) q.remove(0);
            sp(c).edit().putString("q", q.toString()).commit();
        }
    }

    /** שולח את מה שמחכה; מה שלא עבר נשאר לפעם הבאה. לא מה-UI thread */
    private static void flush(Context c) {
        synchronized (LOCK) {
            if (!Prefs.isDash(Prefs.admin(c))) return;
            JSONArray q = queue(c);
            while (q.length() > 0) {
                try { if (!post(c, "text/plain", q.getString(0))) break; }
                catch (Exception e) { break; }
                q.remove(0);
                sp(c).edit().putString("q", q.toString()).commit();
            }
        }
    }

    private static volatile boolean importing;

    static boolean imported(Context c) { return sp(c).getBoolean("old", false); }

    /** כל ההודעות ששמורות בטלפון, פעם אחת, בקבוצות של 200. נכשל באמצע – ינסה שוב (השרת לא שומר כפול) */
    static void importOld(Context c0, Runnable after) {
        final Context c = c0.getApplicationContext();
        if (importing || imported(c) || !Prefs.isDash(Prefs.admin(c))
                || c.checkSelfPermission(android.Manifest.permission.READ_SMS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return;
        importing = true;
        new Thread(() -> {
            try (android.database.Cursor q = c.getContentResolver().query(Telephony.Sms.CONTENT_URI,
                    new String[] { "address", "date", "type", "body" }, "type IN (1,2)", null, "date ASC")) {
                JSONArray batch = new JSONArray();
                boolean ok = q != null;
                while (ok && q.moveToNext()) {
                    String t = q.getString(3);
                    if (t == null || t.isEmpty() || isCode(t)) continue;
                    batch.put(new org.json.JSONObject().put("num", q.getString(0)).put("at", q.getLong(1)).put("out", q.getInt(2) == 2).put("text", t));
                    if (batch.length() >= 200) { ok = post(c, "application/json", batch.toString()); batch = new JSONArray(); }
                }
                if (ok && batch.length() > 0) ok = post(c, "application/json", batch.toString());
                if (ok) sp(c).edit().putBoolean("old", true).apply();
            } catch (Exception e) { /* ינסה שוב */ }
            importing = false;
            if (after != null) new android.os.Handler(android.os.Looper.getMainLooper()).post(after);
        }).start();
    }

    private static boolean post(Context c, String type, String body) {
        try {
            String base = Prefs.admin(c).split("#")[0].replaceAll("/+$", "");
            HttpURLConnection h = (HttpURLConnection) new URL(base + "/task?a=phonesms").openConnection();
            h.setConnectTimeout(8000); h.setReadTimeout(30000);
            h.setRequestMethod("POST"); h.setDoOutput(true);
            String ck = CookieManager.getInstance().getCookie(base + "/");
            if (ck != null) h.setRequestProperty("Cookie", ck);
            h.setRequestProperty("User-Agent", "GatesApp Sms");
            h.setRequestProperty("Content-Type", type + "; charset=utf-8");
            try (OutputStream o = h.getOutputStream()) { o.write(body.getBytes("UTF-8")); }
            return h.getResponseCode() == 200 && "sms".equals(h.getHeaderField("x-got"));
        } catch (Exception e) { return false; }
    }

    static void retry(Context c0) {
        final Context c = c0.getApplicationContext();
        importOld(c, null);
        if (sp(c).getString("q", "[]").length() > 2) new Thread(() -> flush(c)).start();
    }

    public static class Receiver extends BroadcastReceiver {
        @Override public void onReceive(Context c0, Intent i) {
            if (!Telephony.Sms.Intents.SMS_RECEIVED_ACTION.equals(i.getAction())) return;
            final Context c = c0.getApplicationContext();
            final PendingResult done = goAsync();
            new Thread(() -> {
                try {
                    SmsMessage[] parts = Telephony.Sms.Intents.getMessagesFromIntent(i);
                    StringBuilder text = new StringBuilder();
                    for (SmsMessage m : parts) text.append(m.getDisplayMessageBody());
                    if (parts.length > 0 && text.length() > 0 && !isCode(text.toString())) {
                        add(c, parts[0].getDisplayOriginatingAddress() + "\n\n" + text);
                        flush(c);
                    }
                } catch (Exception e) { /* בלי */ }
                done.finish();
            }).start();
        }
    }
}
