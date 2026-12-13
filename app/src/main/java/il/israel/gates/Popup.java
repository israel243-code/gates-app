package il.israel.gates;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.TextView;

/**
 * 🪟 28/11 (הבעלים: "התראה קופצת במסך הרכב, בלי צליל, כשהשער נפתח – גם אם לא פתחתי את האפליקציה; כפתור בהגדרות"):
 * כרטיס קטן בראש המסך ל-4 שניות, מעל כל אפליקציה. מוצג דרך שירות הנגישות של האפליקציה (WakeAccess – בלי הרשאה נוספת);
 * אם הוא כבוי – דרך "תצוגה מעל אפליקציות" אם יש הרשאה. בלי צליל ובלי רטט; לא תופס מגע (אפשר להמשיך לנהוג / ללחוץ מתחתיו).
 */
final class Popup {
    private Popup() {}
    private static String lastText = ""; private static long lastAt = 0;

    static void show(Context c, String text, boolean ok) { show(c, text, ok, 4000); }
    static void show(Context c, String text, boolean ok, final long ms) {
        long now = System.currentTimeMillis();
        synchronized (Popup.class) { if (text.equals(lastText) && now - lastAt < 30000) return; lastText = text; lastAt = now; } // אותה פתיחה מהמנוע המקומי ומהשרת – פעם אחת
        new Handler(Looper.getMainLooper()).post(() -> {
            try {
                WakeAccess a = WakeAccess.inst; Context ctx = a != null ? a : c.getApplicationContext(); int type;
                if (a != null) type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY;
                else if (Build.VERSION.SDK_INT >= 23 && !android.provider.Settings.canDrawOverlays(c)) { LocalEngine.log("🪟 הודעה קופצת: שירות הנגישות כבוי"); return; }
                else type = Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE;
                final WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
                final TextView tv = new TextView(ctx);
                tv.setText(text); tv.setTextSize(28); tv.setTextColor(0xFFFFFFFF); tv.setTypeface(android.graphics.Typeface.DEFAULT_BOLD); tv.setGravity(Gravity.CENTER);
                int px = Ui.dp(ctx, 28), py = Ui.dp(ctx, 16); tv.setPadding(px, py, px, py);
                GradientDrawable bg = new GradientDrawable(); bg.setCornerRadius(Ui.dp(ctx, 24)); bg.setColor(ok ? 0xF0168A3F : 0xF0C62828); tv.setBackground(bg);
                if (Build.VERSION.SDK_INT >= 21) tv.setElevation(Ui.dp(ctx, 8));
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT);
                lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL; lp.y = Ui.dp(ctx, 36);
                wm.addView(tv, lp);
                tv.setAlpha(0f); tv.setTranslationY(-Ui.dp(ctx, 20)); tv.animate().alpha(1f).translationY(0).setDuration(220).start();
                new Handler(Looper.getMainLooper()).postDelayed(() -> tv.animate().alpha(0f).setDuration(300).withEndAction(() -> { try { wm.removeView(tv); } catch (Exception e) { /* כבר הוסר */ } }).start(), ms);
            } catch (Exception e) { LocalEngine.log("🪟 הודעה קופצת נכשלה: " + e.getClass().getSimpleName()); }
        });
    }
}
