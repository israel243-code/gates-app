package il.israel.gates;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;

/**
 * 🚨 13/12 (הבעלים: "האפליקציה ברכב לא הופעלה אוטומטית – שיהיה זיהוי, וכשאני נכנס – הודעה ועדכון"):
 * 11/12–13/12 הרכב כיבה את שירות הנגישות, ובהתנעות האלה האפליקציה לא עלתה לבד (ביומן: "נגישות לא").
 * כל התעוררות לבד (אירוע התנעה / שירות הנגישות) נרשמת עם זמן ההדלקה של הרכב. כשהבעלים פותח את האפליקציה
 * ידנית בהדלקה שבה היא לא התעוררה לבד – זו הפעלה אוטומטית שנכשלה: הודעה קופצת עם הסיבה, ומתקנים מיד
 * (מצב מפתחים מדליק שוב את הנגישות, ובדיקת המתג במסך ההפעלה האוטומטית של BYD), ואחר כך הודעה עם התוצאה.
 */
final class AutoHealth {
    private AutoHealth() {}
    static volatile boolean fixing = false;

    /** זמן ההדלקה של המערכת (מאז שהרכב נדלק), בדיוק של כמה שניות */
    static long boot() { return System.currentTimeMillis() - SystemClock.elapsedRealtime(); }
    static boolean same(long a, long b) { return Math.abs(a - b) < 60000L; }
    static SharedPreferences sp(Context c) { return c.getSharedPreferences("gates", Context.MODE_PRIVATE); }

    /** האפליקציה התעוררה לבד בהדלקה הזו */
    static void woke(Context c) {
        if (Prefs.carScreen(c)) sp(c).edit().putLong("wakeBoot", boot()).apply();
    }

    /** מ-MainActivity.onResume, לפני CarCheck.run: פתיחה ידנית בהדלקה שבה לא הייתה התעוררות לבד */
    static void onOpen(Context c) {
        if (!Prefs.carScreen(c) || !Prefs.auto(c) || Prefs.locUrl(c) == null) return;
        SharedPreferences sp = sp(c); long b = boot();
        if (same(sp.getLong("wakeBoot", 0), b) || same(sp.getLong("missBoot", 0), b)) return; // עלתה לבד / כבר טופל בהדלקה הזו
        if (SystemClock.elapsedRealtime() < 90000L) return; // הרכב רק נדלק – אירוע ההתנעה עוד יכול להגיע
        sp.edit().putLong("missBoot", b).putInt("missN", sp.getInt("missN", 0) + 1).apply();
        boolean a11y = WakeAccess.on(c);
        String why = !a11y ? "שירות הנגישות כובה" : "כנראה הרכב חסם את ההפעלה האוטומטית";
        LocalEngine.log("🚨 ההפעלה האוטומטית לא עבדה בהתנעה הזו (" + why + ") – מתקן");
        Popup.show(c, "⚠️ האפליקציה לא עלתה לבד בהתנעה\n" + why + " – מתקן…", false, 7000);
        fixing = true;
        sp.edit().remove("asVer").remove("asTryVer").remove("asTries").remove("asTryAt").apply(); // בודקים שוב את המתג של BYD
        if (!a11y) { sp.edit().remove("devAt").apply(); DevMode.ensure(c); } // מדליק את הנגישות → WakeAccess מתחבר → AutoStart.afterUpdate
        else if (WakeAccess.inst != null) AutoStart.start(WakeAccess.inst, "לא עלתה לבד בהתנעה");
        final Context x = c.getApplicationContext(); new Thread(() -> LocalEngine.upload(x)).start();
    }

    /** התוצאה של התיקון – הודעה קופצת (פעם אחת) */
    static void result(Context c, boolean ok, String text) {
        if (!fixing) return;
        fixing = false;
        Popup.show(c, ok ? "✅ ההפעלה האוטומטית תוקנה\nבהתנעה הבאה האפליקציה תעלה לבד" : "⚠️ לא הצלחתי לתקן לבד\n" + text, ok, 8000);
    }
}
