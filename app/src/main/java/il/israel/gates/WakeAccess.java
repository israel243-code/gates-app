package il.israel.gates;

import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityEvent;

/**
 * 24/11 (כמו OverDrive): הרכב עוצר את האפליקציה בכיבוי, ואז שום אירוע התנעה לא מגיע אליה.
 * שירות נגישות שהופעל פעם אחת – המערכת מפעילה אותו בעצמה בכל הדלקה, וכך האפליקציה מתעוררת ומתחילה לשדר.
 * 25/11: קורא רק את המסך "ניהול הפעלה אוטומטית" של הרכב, כדי להדליק לבד את ההפעלה האוטומטית אחרי עדכון (AutoStart.java).
 */
public class WakeAccess extends AccessibilityService {
    static volatile WakeAccess inst = null;
    @Override protected void onServiceConnected() {
        inst = this;
        LocalEngine.init(this);
        if (!AutoHealth.fixing) AutoHealth.woke(this); // 🚨 13/12: התעוררות לבד (לא כשהתיקון עצמו הדליק את השירות)
        if (Prefs.carScreen(this)) LocalEngine.log("🖥️ התעוררות: שירות נגישות");
        if (Prefs.carScreen(this) && !LocService.running && Prefs.auto(this)) CarCheck.wakeUi(this);
        CarCheck.run(this, "שירות נגישות");
        if (Prefs.carScreen(this)) { final android.content.Context x = getApplicationContext(); new Thread(() -> LocalEngine.upload(x)).start(); }
        AutoStart.afterUpdate(this); // 🚗 25/11: אחרי עדכון – מדליק לבד את ההפעלה האוטומטית במסך של הרכב
    }

    @Override public boolean onUnbind(android.content.Intent i) { inst = null; return super.onUnbind(i); }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) { }

    /** 🎙️ 13/12 שלב 1 (עוזר קולי מההגה): כל לחיצה על כפתור במסך הרכב נרשמת ביומן ונשלחת לשרת, כדי לדעת איזה כפתור בהגה מגיע אלינו.
     *  רק רישום – תמיד false, כך שהכפתור ממשיך לעשות בדיוק מה שעשה. */
    private long keyUp = 0;
    @Override protected boolean onKeyEvent(android.view.KeyEvent k) {
        try {
            if (!Prefs.carScreen(this)) return false;
            boolean down = k.getAction() == android.view.KeyEvent.ACTION_DOWN;
            if (down && k.getRepeatCount() > 0 && k.getRepeatCount() != 10) return false; // לחיצה ארוכה: רק פעם אחת
            android.view.InputDevice d = k.getDevice();
            LocalEngine.log("🎛️ כפתור: " + android.view.KeyEvent.keyCodeToString(k.getKeyCode()) + " (" + k.getKeyCode() + ") " + (down ? (k.getRepeatCount() > 0 ? "ארוכה" : "לחיצה") : "שחרור")
                + " scan=" + k.getScanCode() + " src=" + k.getSource() + (d != null ? " dev=" + d.getName() : ""));
            final long t = System.currentTimeMillis(); keyUp = t; final android.content.Context x = getApplicationContext();
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> { if (keyUp == t) new Thread(() -> LocalEngine.upload(x)).start(); }, 4000); // נשלח 4 שנ' אחרי הלחיצה האחרונה
        } catch (Throwable e) { /* רישום בלבד */ }
        return false;
    }

    @Override public void onInterrupt() { }

    static boolean on(android.content.Context c) {
        try {
            String s = android.provider.Settings.Secure.getString(c.getContentResolver(), android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            return s != null && s.contains(c.getPackageName() + "/");
        } catch (Exception e) { return false; }
    }
}
