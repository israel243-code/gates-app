package il.israel.gates;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.RemoteViews;

/** 📲 18/12 (הבעלים: "כפתור על השיאומי שיוביל לאפליקציה"; בחר מרכז בקרה + ווידג'ט, היעד לפי ההגדרות):
 *  כפתור במרכז הבקרה (Tile) + ווידג'ט למסך הבית – שניהם פותחים את הכלי שנבחר בהגדרות ("לאן הכפתור מוביל").
 *  בדשבורד: ‎#go-<כלי> (dash-ui goDeep); בלי מצב מנהל – פשוט פותחים את האפליקציה. */
final class QuickGo {
    private QuickGo() {}

    // 18/12 (הבעלים: "לכל מה שיש בכלים, וגם למסך הבית"): המסכים הראשיים + כל הכלים בדשבורד (dash-ui goDeep)
    static final String[] KEYS = {"home", "tasks", "money", "fit", "grants", "chat", "mtg", "radio", "house", "tmap", "gates", "share", "map", "router", "charge", "conn", "help", "ideas", "clips", "cal", "files", "claude", "ppl", "fb", "mkt", "fdb", "sig", "sec", "gpt", "rnd", "car", "alarm"};
    static final String[] LABELS = {"🏠 מסך הבית", "📋 משימות", "💰 כסף", "🏃 כושר", "💼 עבודה", "💬 צ'אט", "🎙️ הקלטת פגישה", "📻 רדיו", "🏠 הבית – מזגנים", "🗺️ שמות ותגיות", "🚪 שערים", "🔗 קישורים ומשתמשים", "🛠️ ניהול שערים", "📡 הנתב בבית", "🔌 עמדות טעינה", "🩺 חיבורים ומערכת", "🤖 מה אפשר לכתוב לבוט", "💡 רעיונות לפיתוח", "🎥 קליפים מהרכב", "📅 יומן גוגל", "📁 הקבצים שלי", "🤖 חשבונות Claude", "👤 אנשים", "📘 חיבור פייסבוק", "🛒 סוכן מרקטפלייס", "🔑 מאגר המשפחות", "✍️ מסמכים לחתימה", "🔐 בדיקות אבטחה", "🔍 בדיקות שרתים נוספים", "🗣️ שולחן עגול", "🚗 הרכב", "⏰ שעון מעורר"};

    static boolean admin(Context c) { return Prefs.isDash(Prefs.admin(c)); }
    static String key(Context c) {
        String k = c.getSharedPreferences("gates", Context.MODE_PRIVATE).getString("quickGo", "tasks");
        for (String x : KEYS) if (x.equals(k)) return k;
        return "tasks";
    }
    static void setKey(Context c, String k) { c.getSharedPreferences("gates", Context.MODE_PRIVATE).edit().putString("quickGo", k).apply(); refresh(c); }
    static String label(Context c) {
        if (!admin(c)) return "🚪 שערים";
        String k = key(c);
        for (int i = 0; i < KEYS.length; i++) if (KEYS[i].equals(k)) return LABELS[i];
        return LABELS[0];
    }

    static Intent intent(Context c) {
        if (admin(c) && "alarm".equals(key(c))) return new Intent(c, Alarm.SetActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP); // ⏰ ישר לשעון המעורר של האפליקציה
        Intent i = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (admin(c)) {
            String k = key(c);
            i.putExtra("openHash", "go-" + k);
            if ("mtg".equals(k)) i.putExtra("mtgStart", true);
        }
        return i;
    }
    static PendingIntent pending(Context c) {
        return PendingIntent.getActivity(c, 4401, intent(c), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** אחרי שינוי בהגדרות – הווידג'טים והכפתור מתעדכנים לשם החדש */
    static void refresh(Context c) {
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            int[] ids = m.getAppWidgetIds(new ComponentName(c, Widget.class));
            for (int id : ids) m.updateAppWidget(id, views(c));
        } catch (Exception e) { /* בלי ווידג'ט */ }
        try { TileService.requestListeningState(c, new ComponentName(c, QTile.class)); } catch (Exception e) { /* בלי */ }
    }

    static RemoteViews views(Context c) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.quick_widget);
        v.setTextViewText(R.id.qwText, label(c));
        v.setOnClickPendingIntent(R.id.qwRoot, pending(c));
        return v;
    }

    /** ווידג'ט למסך הבית */
    public static final class Widget extends AppWidgetProvider {
        @Override public void onUpdate(Context c, AppWidgetManager m, int[] ids) { for (int id : ids) m.updateAppWidget(id, views(c)); }
    }

    /** כפתור במרכז הבקרה (התפריט שיורד מלמעלה) */
    public static final class QTile extends TileService {
        @Override public void onStartListening() {
            Tile t = getQsTile(); if (t == null) return;
            String l = label(this);
            t.setLabel(l.contains(" ") ? l.substring(l.indexOf(' ') + 1) : l);
            t.setState(Tile.STATE_ACTIVE);
            t.updateTile();
        }
        @Override public void onClick() {
            if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(pending(this));
            else startActivityAndCollapse(intent(this));
        }
    }
}
