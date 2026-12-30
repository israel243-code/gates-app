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
            String base = Prefs.admin(c).split("#")[0].replaceAll("/+$", "");
            while (q.length() > 0) {
                try {
                    HttpURLConnection h = (HttpURLConnection) new URL(base + "/task?a=phonesms").openConnection();
                    h.setConnectTimeout(4000); h.setReadTimeout(4000);
                    h.setRequestMethod("POST"); h.setDoOutput(true);
                    String ck = CookieManager.getInstance().getCookie(base + "/");
                    if (ck != null) h.setRequestProperty("Cookie", ck);
                    h.setRequestProperty("User-Agent", "GatesApp Sms");
                    h.setRequestProperty("Content-Type", "text/plain; charset=utf-8");
                    try (OutputStream o = h.getOutputStream()) { o.write(q.getString(0).getBytes("UTF-8")); }
                    if (h.getResponseCode() != 200 || !"sms".equals(h.getHeaderField("x-got"))) break;
                } catch (Exception e) { break; }
                q.remove(0);
                sp(c).edit().putString("q", q.toString()).commit();
            }
        }
    }

    static void retry(Context c0) {
        final Context c = c0.getApplicationContext();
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
