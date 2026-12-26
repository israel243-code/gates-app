package il.israel.gates;

import android.app.Activity;
import android.app.DatePickerDialog;
import android.app.NotificationManager;
import android.app.TimePickerDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.Calendar;
import java.util.Iterator;

/**
 * 🚗 26/12: הרכב אצל מישהו אחר (רק במסך הרכב):
 * 🔧 מצב פרטיות – ההגדרות נשמרות בשרת, המפתח של הרכב מבוטל, וכל הנתונים המקומיים נמחקים (WipeActivity). חוזרים עם הברקוד.
 * ⏸️ השבתת שערים – השרת לא פותח שערים לבקשת הרכב, עד שעה שנבחרה או עד ביטול. הביטול מכאן – אחרי התבנית.
 * למסך הרכב מפתח משלו (לא הקישור האישי של הטלפון), כדי שאפשר יהיה לנתק רק אותו.
 */
final class CarSafe {
    private CarSafe() {}
    private static final String[] FLAGS = {"auto", "carPop", "nOpen", "nFail", "nSound", "nService", "adminView"}, TEXTS = {"uiMode", "quickGo"};
    private static volatile boolean busy = false;

    private static SharedPreferences sp(Context c) { return c.getSharedPreferences("gates", Context.MODE_PRIVATE); }
    static boolean hasKey(Context c) { return Prefs.valid(Prefs.url(c)) && sp(c).getBoolean("carKey", false); }
    static void setKey(Context c, String link) { Prefs.setUrl(c, link); sp(c).edit().putBoolean("carKey", true).apply(); }

    /** פנייה לשרת (רק מחוץ לתהליכון של המסך). null = אין תשובה */
    private static JSONObject api(Context c, String act, String body) {
        String s = Prefs.url(c); if (!Prefs.valid(s)) return null;
        Uri u = Uri.parse(s);
        String r = MainActivity.http(u.getScheme() + "://" + u.getAuthority() + u.getPath().replaceAll("/+$", "") + "/gcfg?t=" + Uri.encode(u.getQueryParameter("t")) + "&dev=car&car=" + act, body);
        try { return new JSONObject(r); } catch (Exception e) { return null; }
    }

    // ---------- מפתח משלו, גיבוי ושחזור ----------
    /** מסך שחובר עם הקישור האישי – מחליף אותו במפתח משלו; done רץ על המסך אחרי ההחלפה */
    static void ensureKey(Activity a, Runnable done) {
        if (!Prefs.carScreen(a) || !Prefs.valid(Prefs.url(a)) || hasKey(a) || busy) return;
        busy = true;
        final String old = Prefs.url(a);
        new Thread(() -> {
            JSONObject j = api(a, "key", "");
            a.runOnUiThread(() -> {
                busy = false;
                if (j == null || !j.optBoolean("ok") || !old.equals(Prefs.url(a))) return; // בלי רשת – ננסה בפתיחה הבאה
                if (j.optBoolean("same")) { sp(a).edit().putBoolean("carKey", true).apply(); return; }
                if (!Prefs.valid(j.optString("link"))) return;
                done.run(); // לפני ההחלפה: הדף הפתוח עוד מזוהה כדף השערים
                setKey(a, j.optString("link"));
                LocalEngine.log("🔑 מסך הרכב קיבל מפתח משלו");
                backup(a);
            });
        }).start();
    }

    private static String settings(Context c) {
        JSONObject o = new JSONObject();
        try {
            SharedPreferences p = sp(c);
            for (String k : FLAGS) if (p.contains(k)) o.put(k, p.getBoolean(k, false));
            for (String k : TEXTS) if (p.contains(k)) o.put(k, p.getString(k, ""));
            o.put("fav", RadioService.prefs(c).getString("fav", ""));
        } catch (Exception e) { /* הגדרה פגומה – בלעדיה */ }
        return o.toString();
    }

    static void backup(Context c0) {
        final Context c = c0.getApplicationContext();
        if (!Prefs.carScreen(c) || !hasKey(c) || sp(c).getBoolean("carRestore", false)) return; // עוד לא שוחזר – לא דורסים את הגיבוי בברירות מחדל
        new Thread(() -> api(c, "save", "set=" + Uri.encode(settings(c)))).start();
    }

    /** אחרי חיבור בברקוד: המפתח נשמר, וההגדרות מהשרת (carRestore = עוד לא הגיעו; ננסה שוב בפתיחה הבאה) */
    static void paired(Activity a, String link) { setKey(a, link); sp(a).edit().putBoolean("carRestore", true).apply(); }
    static void restore(Activity a) {
        if (!hasKey(a) || !sp(a).getBoolean("carRestore", false)) return;
        new Thread(() -> {
            JSONObject j = api(a, "load", ""), o = j == null ? null : j.optJSONObject("set");
            if (j == null || !j.optBoolean("ok") || !sp(a).getBoolean("carRestore", false)) return;
            sp(a).edit().putBoolean("carRestore", false).apply();
            if (o == null || o.length() == 0) return;
            SharedPreferences.Editor e = sp(a).edit();
            for (Iterator<String> it = o.keys(); it.hasNext(); ) {
                String k = it.next();
                if ("fav".equals(k)) RadioService.prefs(a).edit().putString("fav", o.optString(k)).apply();
                else if (java.util.Arrays.asList(FLAGS).contains(k)) e.putBoolean(k, o.optBoolean(k));
                else if (java.util.Arrays.asList(TEXTS).contains(k)) e.putString(k, o.optString(k));
            }
            e.apply();
            LocalEngine.log("↩️ הגדרות הרכב שוחזרו מהשרת");
            a.runOnUiThread(() -> { Toast.makeText(a, "✅ ההגדרות שוחזרו", Toast.LENGTH_LONG).show(); if (Prefs.auto(a)) CarCheck.run(a, "אחרי שחזור"); else if (LocService.running) LocService.stop(a); });
        }).start();
    }

    // ---------- הכרטיסים בהגדרות ----------
    static void cards(Activity a, LinearLayout root) {
        LinearLayout k = Ui.card(a, root, "⏸️ השבתת שערים");
        TextView st = Ui.note(a, k, "⏳ בודק מול השרת…");
        LinearLayout btns = new LinearLayout(a); btns.setOrientation(LinearLayout.VERTICAL); k.addView(btns);
        load(a, st, btns);

        LinearLayout w = Ui.card(a, root, "🔧 מצב פרטיות (מוסך)");
        Ui.note(a, w, "מנתק את מסך הרכב ומוחק ממנו את כל מה שהאפליקציה שמרה: החיבור, ההגדרות, ההיסטוריה ותבנית הנעילה. ההגדרות נשמרות בשרת וחוזרות אחרי סריקת הברקוד מהטלפון.");
        Ui.button(a, w, "🔧 נתק ומחק את הנתונים מהרכב", false, v -> askWipe(a));
    }

    private static void load(Activity a, TextView st, LinearLayout btns) {
        new Thread(() -> { JSONObject j = api(a, "state", ""); a.runOnUiThread(() -> draw(a, st, btns, j)); }).start();
    }

    private static void draw(Activity a, TextView st, LinearLayout btns, JSONObject j) {
        btns.removeAllViews();
        if (j == null || !j.optBoolean("ok")) { st.setText("📵 אין תשובה מהשרת – אי אפשר לשנות כרגע."); Ui.button(a, btns, "🔄 נסה שוב", false, v -> load(a, st, btns)); return; }
        JSONObject p = j.optJSONObject("pause");
        if (p == null) {
            st.setText("כשהרכב אצל מישהו אחר: השערים לא ייפתחו ממסך הרכב, לא לבד ולא בכפתור. מהטלפון הם נפתחים כרגיל.");
            Ui.button(a, btns, "⏰ השבת עד שעה שאבחר", true, v -> pick(a, t -> set(a, st, btns, "until=" + t)));
            Ui.button(a, btns, "✋ השבת עד שאבטל", false, v -> set(a, st, btns, "until=0"));
            return;
        }
        st.setText(p.optString("text"));
        // תבנית שנוצרה אחרי ההשבתה = אולי לא הבעלים יצר אותה – אז מבטלים רק מהטלפון
        if (CarLock.setAt(a) > p.optLong("at")) Ui.note(a, btns, "הביטול – מהטלפון שלך, בדף השערים.");
        else Ui.button(a, btns, "▶️ בטל את ההשבתה", true, v -> set(a, st, btns, "off=1"));
    }

    private static void set(Activity a, TextView st, LinearLayout btns, String body) {
        new Thread(() -> {
            JSONObject j = api(a, "pause", body);
            a.runOnUiThread(() -> {
                Toast.makeText(a, j == null ? "📵 אין אינטרנט – לא נשמר" : j.optString("r", "⚠️ לא נשמר"), Toast.LENGTH_LONG).show();
                if (j != null && j.optBoolean("ok")) { LocalEngine.log(j.optString("r")); draw(a, st, btns, j); }
            });
        }).start();
    }

    private static void pick(Activity a, java.util.function.LongConsumer ok) {
        final Calendar c = Calendar.getInstance();
        DatePickerDialog d = new DatePickerDialog(a, (x, y, m, day) -> new TimePickerDialog(a, (x2, h, min) -> {
            c.set(y, m, day, h, min, 0);
            if (c.getTimeInMillis() < System.currentTimeMillis() + 60000) { Toast.makeText(a, "⚠️ השעה הזו כבר עברה", Toast.LENGTH_LONG).show(); return; }
            ok.accept(c.getTimeInMillis());
        }, (c.get(Calendar.HOUR_OF_DAY) + 1) % 24, 0, true).show(), c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH));
        d.getDatePicker().setMinDate(System.currentTimeMillis() - 1000);
        d.show();
    }

    // ---------- 🔧 מחיקה ----------
    private static void askWipe(Activity a) {
        if (MeetingRecService.on) { Toast.makeText(a, "🎙️ קודם מסיימים את הקלטת הפגישה", Toast.LENGTH_LONG).show(); return; }
        Ui.dialog(a).setTitle("🔧 לנתק ולמחוק מהרכב?")
                .setMessage("כל מה שהאפליקציה שמרה במסך הרכב יימחק, והיא תתנתק. כדי לחזור: סורקים את הברקוד מהטלפון שלך, וההגדרות חוזרות. תבנית נעילה בוחרים מחדש.\n\nלא נמחקים: סרטוני המצלמה בכרטיס, קבצים שהורדת, אפליקציות אחרות, ואנשי קשר שהרכב שמר מהבלוטות'.")
                .setPositiveButton("כן, נתק ומחק", (d, w) -> {
                    Toast.makeText(a, "⏳ שומר את ההגדרות בשרת…", Toast.LENGTH_LONG).show();
                    new Thread(() -> prepare(a)).start();
                }).setNegativeButton("ביטול", null).show();
    }

    private static void prepare(Activity a) {
        LocalEngine.log("🔧 מצב פרטיות – מנתק ומוחק");
        LocalEngine.upload(a); MeetingRecService.sendPending(a); WorkoutService.sendPending(a);
        final int left = MeetingRecService.pendingCount(a) + WorkoutService.pendingCount(a);
        String ck = null; try { if (Prefs.isDash(Prefs.admin(a))) ck = android.webkit.CookieManager.getInstance().getCookie(Prefs.admin(a)); } catch (Exception e) { /* אין */ }
        final String body = (sp(a).getBoolean("carRestore", false) ? "" : "set=" + Uri.encode(settings(a)) + "&") + "dc=" + Uri.encode(ck == null ? "" : ck);
        JSONObject j = left > 0 ? null : api(a, "wipe", body);
        final boolean ok = j != null && j.optBoolean("ok");
        a.runOnUiThread(() -> {
            if (ok) { wipe(a); return; }
            if (a.isFinishing()) return;
            Ui.dialog(a).setTitle(left > 0 ? "⚠️ יש הקלטה או אימון שלא נשלחו" : "⚠️ השרת לא ענה")
                    .setMessage(left > 0 ? "אם תמחק עכשיו הם יאבדו. עדיף לחכות לאינטרנט ולנסות שוב." : "אפשר למחוק עכשיו, אבל יחזרו רק ההגדרות מהגיבוי האחרון. את המפתח של הרכב אפשר לבטל אחר כך ברשימת המכשירים בדשבורד. עדיף לחכות לאינטרנט ולנסות שוב.")
                    .setPositiveButton("מחק בכל זאת", (d, w) -> new Thread(() -> { api(a, "wipe", body); a.runOnUiThread(() -> wipe(a)); }).start())
                    .setNegativeButton("ביטול", null).show();
        });
    }

    /** על התהליכון של המסך: עוצר הכול, מרוקן את ההגדרות, ומעביר ל-WipeActivity (תהליך נפרד) שמוחק את הקבצים */
    private static void wipe(Activity a) {
        LocService.stop(a); ClipAgent.stop();
        try { a.stopService(new Intent(a, RadioService.class)); } catch (Exception e) { /* לא פועל */ }
        try { a.getSystemService(NotificationManager.class).cancelAll(); } catch (Exception e) { /* אין */ }
        Intent i = new Intent(a, WipeActivity.class).putExtra("pid", android.os.Process.myPid()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        if (sp(a).contains("carScreen")) i.putExtra("carScreen", Prefs.carScreen(a)); // לא מידע אישי – כדי שהמסך יישאר במצב רכב
        MainActivity.wipeAdmin(a);
        try { String[] fs = new java.io.File(a.getDataDir(), "shared_prefs").list(); if (fs != null) for (String f : fs) if (f.endsWith(".xml")) a.getSharedPreferences(f.substring(0, f.length() - 4), Context.MODE_PRIVATE).edit().clear().commit(); } catch (Exception e) { /* WipeActivity מוחק את הקבצים */ }
        try { java.security.KeyStore ks = java.security.KeyStore.getInstance("AndroidKeyStore"); ks.load(null); for (String al : java.util.Collections.list(ks.aliases())) ks.deleteEntry(al); } catch (Exception e) { /* אין */ }
        a.startActivity(i);
    }
}
